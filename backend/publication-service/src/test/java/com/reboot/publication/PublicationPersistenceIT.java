package com.reboot.publication;

import com.reboot.publication.model.Publication;
import com.reboot.publication.model.ConsumedEvent;
import com.reboot.publication.model.PublicationMedia;
import com.reboot.publication.model.PublicationOutbox;
import com.reboot.publication.model.PublicationType;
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

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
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

    @Test
    void startsWithFlywaySchemaAndReportsDatabaseHealth() {
        assertThat(jdbcTemplate.queryForObject("select current_database()", String.class))
                .isEqualTo("publication_db");
        assertThat(jdbcTemplate.queryForObject("select rolname from pg_roles where rolname = current_user "
                + "and not (rolsuper or rolcreatedb or rolcreaterole)", String.class))
                .isEqualTo(requiredEnvironment("PUBLICATION_TEST_DB_USER"));
        assertThat(flyway.info().applied()).hasSize(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT to_regclass('public.publication_media') IS NOT NULL", Boolean.class)).isTrue();
        assertThat(restTemplate.getForEntity("/actuator/health", String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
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
                });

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

        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO publications (device_id, owner_user_id, publication_type, status)
                VALUES (?, ?, 'SALE', 'DRAFT')
                """, deviceId, UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Set " + name + " for Publication PostgreSQL integration tests");
        }
        return value;
    }
}
