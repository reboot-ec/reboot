package com.reboot.publication;

import com.reboot.publication.event.PublicationEventTopics;
import com.reboot.publication.model.Publication;
import com.reboot.publication.model.ConsumedEvent;
import com.reboot.publication.model.PublicationMedia;
import com.reboot.publication.model.PublicationOutbox;
import com.reboot.publication.model.PublicationType;
import com.reboot.publication.model.PublicationStatus;
import org.springframework.data.domain.PageRequest;
import com.reboot.publication.repository.ConsumedEventRepository;
import com.reboot.publication.repository.PublicationMediaRepository;
import com.reboot.publication.repository.PublicationOutboxRepository;
import com.reboot.publication.repository.PublicationRepository;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "publication.messaging.enabled=false", webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PublicationPersistenceIT {

    @DynamicPropertySource
    static void localPostgres(DynamicPropertyRegistry registry) {
        String url = System.getenv("PUBLICATION_TEST_JDBC_URL");
        if (!PublicationTestJdbcUrl.isLocal(url)) {
            throw new IllegalStateException(
                    "Set PUBLICATION_TEST_JDBC_URL to the loopback Publication PostgreSQL test database");
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> requiredEnvironment("PUBLICATION_TEST_DB_USER"));
        registry.add("spring.datasource.password", () -> requiredEnvironment("PUBLICATION_TEST_DB_PASSWORD"));
        registry.add("spring.datasource.hikari.data-source-properties.sslmode", () -> "disable");
    }

    @Autowired
    private PublicationRepository publicationRepository;

    @Autowired
    private PublicationMediaRepository publicationMediaRepository;

    @Autowired
    private PublicationOutboxRepository publicationOutboxRepository;

    @Autowired
    private ConsumedEventRepository consumedEventRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Flyway flyway;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private com.reboot.publication.service.impl.PublicationServiceImpl service;

    @Autowired
    private org.springframework.transaction.support.TransactionTemplate transactions;

    @PersistenceContext
    private EntityManager entityManager;

    @Test
    void rollbackAndConcurrentReplayKeepInboxCancellationAndOutboxTogether() {
        UUID device = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        UUID id = publicationRepository.saveAndFlush(
                new Publication(device, UUID.randomUUID(), null, PublicationType.SALE)).getId();
        Runnable deliver = () -> service.invalidateDevice(event, "device.condition-updated.v1", device, 2L);
        try {
            transactions.executeWithoutResult(tx -> {
                deliver.run();
                tx.setRollbackOnly();
            });
            assertThat(consumedEventRepository.existsById(event)).isFalse();
            assertThat(publicationRepository.findById(id).orElseThrow().getStatus().name()).isEqualTo("DRAFT");
            assertThat(eventCount(id)).isZero();
            var other = java.util.concurrent.CompletableFuture.runAsync(deliver);
            deliver.run();
            other.join();
            assertThat(consumedEventRepository.existsById(event)).isTrue();
            assertThat(publicationRepository.findById(id).orElseThrow().getStatus().name()).isEqualTo("CANCELLED");
            assertThat(eventCount(id)).isOne();
        } finally {
            jdbcTemplate.update("delete from publication_outbox where publication_id=?", id);
            jdbcTemplate.update("delete from publications where id=?", id);
            jdbcTemplate.update("delete from consumed_events where event_id=?", event);
            jdbcTemplate.update("delete from device_observations where device_id=?", device);
        }
    }

    private int eventCount(UUID id) {
        return jdbcTemplate.queryForObject("select count(*) from publication_outbox where publication_id=?",
                Integer.class, id);
    }

    @Autowired
    private com.reboot.publication.repository.OutboxDispatchRepository dispatch;

    @Test
    @Transactional
    @SuppressWarnings("unchecked")
    void failedBrokerAckDefersRetryWithoutMarkingPublished() {
        UUID id = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        String legacyTopic = "publication.published.v1";
        String topic = PublicationEventTopics.ALL_PUBLICATION_EVENTS;
        jdbcTemplate.update("""
                insert into publication_outbox(event_id, publication_id, topic, payload, next_attempt_at)
                values (?, ?, ?, '{\"eventType\":\"publication.published.v1\"}', '-infinity')
                """, event, id, legacyTopic);
        var message = dispatch.lockNextPending().orElseThrow();
        assertThat(message.eventId()).isEqualTo(event);
        org.springframework.kafka.core.KafkaTemplate<String, String> kafka =
                org.mockito.Mockito.mock(org.springframework.kafka.core.KafkaTemplate.class);
        org.mockito.Mockito.when(kafka.send(topic, id.toString(), message.payload()))
                .thenReturn(java.util.concurrent.CompletableFuture.failedFuture(
                        new org.apache.kafka.common.errors.TimeoutException()));
        var publisher = new com.reboot.publication.event.PublicationOutboxPublisher(dispatch, kafka);
        publisher.publishNext();
        assertThat(jdbcTemplate.queryForObject("""
                select published_at is null and attempts=1 and next_attempt_at > current_timestamp
                from publication_outbox where event_id=?
                """, Boolean.class, event)).isTrue();

        jdbcTemplate.update("update publication_outbox set attempts=9, next_attempt_at='-infinity' where event_id=?", event);
        publisher.publishNext();
        assertThat(jdbcTemplate.queryForObject("""
                select published_at is null and attempts=10 and next_attempt_at='infinity'
                from publication_outbox where event_id=?
                """, Boolean.class, event)).isTrue();
        assertThat(dispatch.lockNextPending()).isEmpty();
        jdbcTemplate.update("""
                update publication_outbox set next_attempt_at=current_timestamp
                where event_id=? and published_at is null and next_attempt_at='infinity'
                """, event);
        org.mockito.Mockito.when(kafka.send(topic, id.toString(), message.payload()))
                .thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
        publisher.publishNext();
        assertThat(jdbcTemplate.queryForObject("""
                select published_at is not null and attempts=10 from publication_outbox where event_id=?
                """, Boolean.class, event)).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "select topic from publication_outbox where event_id=?", String.class, event)).isEqualTo(topic);
    }

    @Test
    void startsWithFlywaySchemaAndReportsDatabaseHealth() {
        assertThat(jdbcTemplate.queryForObject("select current_database()", String.class))
                .isEqualTo("publication_test_db");
        assertThat(jdbcTemplate.queryForObject("select rolname from pg_roles where rolname = current_user "
                + "and not (rolsuper or rolcreatedb or rolcreaterole)", String.class))
                .isEqualTo(requiredEnvironment("PUBLICATION_TEST_DB_USER"));
        assertThat(flyway.info().applied()).hasSize(5);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT to_regclass('public.publication_media') IS NOT NULL", Boolean.class)).isTrue();
        assertThat(restTemplate.getForEntity("/actuator/health", String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    @Transactional
    void searchesPublishedItemsWithEitherTextFilterOmitted() {
        String marker = UUID.randomUUID().toString();
        Publication item = new Publication(UUID.randomUUID(), UUID.randomUUID(), null, PublicationType.SALE);
        item.setCategory("Laptop-" + marker);
        item.setLocation("Quito-" + marker);
        item.setStatus(PublicationStatus.PUBLISHED);
        publicationRepository.saveAndFlush(item);

        var page = PageRequest.of(0, 10);
        assertThat(publicationRepository.findPublications(null, "TOP-" + marker, null, page).getContent())
                .containsExactly(item);
        assertThat(publicationRepository.findPublications(null, null, "ITO-" + marker, page).getContent())
                .containsExactly(item);
    }

    @Test
    @Transactional
    void persistsPublicationAndEnforcesOneActivePublicationPerDevice() {
        UUID deviceId = UUID.randomUUID();
        Publication publication = new Publication(deviceId, UUID.randomUUID(), null, PublicationType.SALE);
        publication.setTitle("Refurbished laptop");
        publication.setPrice(new BigDecimal("125.00"));

        Publication saved = publicationRepository.saveAndFlush(publication);

        assertThat(publicationRepository.findById(saved.getId()))
                .get()
                .satisfies(reloaded -> {
                    assertThat(reloaded.getDeviceId()).isEqualTo(deviceId);
                    assertThat(reloaded.getTitle()).isEqualTo("Refurbished laptop");
                    assertThat(reloaded.getPrice()).isEqualByComparingTo("125.00");
                    assertThat(reloaded.getCreatedAt()).isNotNull();
                    assertThat(reloaded.getUpdatedAt()).isNotNull();
                    assertThat(reloaded.getVersion()).isZero();
                });
        saved.setTitle("Updated laptop");
        publicationRepository.saveAndFlush(saved);
        assertThat(publicationRepository.findById(saved.getId())).get()
                .extracting(Publication::getVersion)
                .isEqualTo(1L);

        PublicationMedia media = publicationMediaRepository.saveAndFlush(
                new PublicationMedia(saved.getId(), "publications/test-image.jpg"));
        assertThat(publicationMediaRepository.findByPublicationIdOrderByDisplayOrderAsc(saved.getId()))
                .extracting(PublicationMedia::getId)
                .containsExactly(media.getId());

        UUID eventId = UUID.randomUUID();
        PublicationOutbox outbox = publicationOutboxRepository.saveAndFlush(new PublicationOutbox(
                eventId, saved.getId(), "publication.created.v1",
                JsonNodeFactory.instance.objectNode().put("publicationId", saved.getId().toString())));
        assertThat(publicationOutboxRepository.findById(eventId))
                .get()
                .satisfies(reloaded -> {
                    assertThat(reloaded.getPayload().path("publicationId").asText())
                            .isEqualTo(saved.getId().toString());
                    assertThat(reloaded.getNextAttemptAt()).isNotNull();
                });
        assertThat(outbox.getOccurredAt()).isNotNull();

        ConsumedEvent consumedEvent = consumedEventRepository.saveAndFlush(
                new ConsumedEvent(UUID.randomUUID(), "device.status.changed.v1"));
        assertThat(consumedEventRepository.findById(consumedEvent.getEventId()))
                .get()
                .extracting(reloaded -> reloaded.getEventType())
                .isEqualTo("device.status.changed.v1");

        saved.setStatus(com.reboot.publication.model.PublicationStatus.CLOSED);
        publicationRepository.saveAndFlush(saved);
        Publication replacement = new Publication(deviceId, UUID.randomUUID(), null, PublicationType.SALE);
        replacement.setStatus(com.reboot.publication.model.PublicationStatus.PUBLISHED);
        assertThat(publicationRepository.saveAndFlush(replacement).getStatus())
                .isEqualTo(com.reboot.publication.model.PublicationStatus.PUBLISHED);

        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO publications (device_id, owner_user_id, publication_type, status)
                VALUES (?, ?, 'SALE', 'DRAFT')
                """, deviceId, UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void rejectsUpdateFromAStaleOptimisticLockVersion() {
        Publication original = publicationRepository.saveAndFlush(
                new Publication(UUID.randomUUID(), UUID.randomUUID(), null, PublicationType.SALE));
        Publication stale = publicationRepository.findById(original.getId()).orElseThrow();
        entityManager.detach(stale);

        Publication current = publicationRepository.findById(original.getId()).orElseThrow();
        current.setTitle("Current version");
        publicationRepository.saveAndFlush(current);

        stale.setTitle("Stale version");
        assertThatThrownBy(() -> publicationRepository.saveAndFlush(stale))
                .isInstanceOf(org.springframework.orm.ObjectOptimisticLockingFailureException.class);
        assertThat(publicationOutboxRepository.findAll())
                .noneMatch(event -> event.getPublicationId().equals(original.getId()));
    }

    @Test
    void concurrentActivePublicationsForOneDeviceAllowOnlyOneCommit() throws Exception {
        UUID deviceId = UUID.randomUUID();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            CompletableFuture<Boolean> first = CompletableFuture.supplyAsync(
                    () -> tryCreateActivePublication(deviceId, ready, start));
            CompletableFuture<Boolean> second = CompletableFuture.supplyAsync(
                    () -> tryCreateActivePublication(deviceId, ready, start));

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            CompletableFuture.allOf(first, second).get(20, TimeUnit.SECONDS);

            assertThat(List.of(first.join(), second.join())).containsExactlyInAnyOrder(true, false);
            assertThat(jdbcTemplate.queryForObject("""
                    select count(*) from publications
                    where device_id=? and status in ('DRAFT', 'PENDING_CONFIRMATION', 'PUBLISHED')
                    """, Integer.class, deviceId)).isOne();
        } finally {
            start.countDown();
            jdbcTemplate.update("""
                    delete from publication_outbox
                    where publication_id in (select id from publications where device_id=?)
                    """, deviceId);
            jdbcTemplate.update("delete from publications where device_id=?", deviceId);
        }
    }

    private boolean tryCreateActivePublication(UUID deviceId, CountDownLatch ready, CountDownLatch start) {
        ready.countDown();
        try {
            if (!start.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting to start concurrent publication inserts.");
            }
            transactions.executeWithoutResult(transaction -> {
                Publication publication = new Publication(deviceId, UUID.randomUUID(), null, PublicationType.SALE);
                publication.setStatus(com.reboot.publication.model.PublicationStatus.PUBLISHED);
                publicationRepository.saveAndFlush(publication);
            });
            return true;
        } catch (DataIntegrityViolationException expected) {
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to insert a publication.", interrupted);
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Set " + name + " for Publication PostgreSQL integration tests");
        }
        return value;
    }
}
