package com.reboot.device;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reboot.device.config.DevicePrincipal;
import com.reboot.device.model.Device;
import com.reboot.device.model.DeviceChangeType;
import com.reboot.device.model.DeviceCondition;
import com.reboot.device.model.DeviceHistory;
import com.reboot.device.model.DeviceStatus;
import com.reboot.device.repository.DeviceHistoryRepository;
import com.reboot.device.repository.DeviceRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import com.reboot.device.dto.DeviceCreateRequest;
import com.reboot.device.event.DeviceOutboxPublisher;
import com.reboot.device.repository.OutboxRepository;
import com.reboot.device.service.DeviceService;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "device.outbox.enabled=false")
class DevicePersistenceIT {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DeviceRepository devices;

    @Autowired
    private DeviceHistoryRepository history;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private DeviceService service;

    @Autowired
    private OutboxRepository outbox;

    @Autowired
    private TransactionTemplate transactions;

    @DynamicPropertySource
    static void localPostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", () -> System.getenv("DEVICE_TEST_KAFKA"));
        String url = System.getenv("DEVICE_TEST_JDBC_URL");
        if (!DeviceTestJdbcUrl.isLocal(url)) {
            throw new IllegalStateException("Set DEVICE_TEST_JDBC_URL to the loopback Device PostgreSQL test database");
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> requiredEnvironment("DEVICE_TEST_DB_USER"));
        registry.add("spring.datasource.password", () -> requiredEnvironment("DEVICE_TEST_DB_PASSWORD"));
    }

    @Test
    void postgresSchemaWasCreatedByFlywayUsingAnApplicationRole() {
        assertThat(jdbc.queryForObject("select current_database()", String.class)).isEqualTo("device_test_db");
        assertThat(jdbc.queryForObject("select rolname from pg_roles where rolname = current_user "
                + "and not (rolsuper or rolcreatedb or rolcreaterole)", String.class))
                .isEqualTo(requiredEnvironment("DEVICE_TEST_DB_USER"));
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where version = '1' and success",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                select count(*) from information_schema.tables
                where table_schema = 'public' and table_name in ('devices', 'device_history')
                """, Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForList("""
                select indexname from pg_indexes where schemaname = 'public' and tablename = 'devices'
                    and indexdef like '%WHERE%IS NOT NULL%'
                """, String.class))
                .containsExactlyInAnyOrder("devices_user_scope_idx", "devices_organization_scope_idx");
    }

    @Test
    @Transactional
    void persistsBothOwnerScopesAndReadsVersionedHistory() throws Exception {
        UUID user = UUID.randomUUID();
        UUID organization = UUID.randomUUID();
        Device personal = devices.saveAndFlush(new Device(user, null, "Laptop"));
        Device shared = new Device(null, organization, "Monitor");
        shared.setCondition(DeviceCondition.WORKING);
        devices.saveAndFlush(shared);

        OffsetDateTime occurredAt = OffsetDateTime.now(ZoneOffset.UTC).withNano(0);
        var changes = json.readTree("""
                {"fields":["deviceType","condition","status"]}
                """);
        history.saveAndFlush(new DeviceHistory(personal, DeviceChangeType.CREATED, user, changes, occurredAt));
        assertThat(personal.getVersion()).isZero();
        assertThat(personal.getCreatedAt()).isNotNull();
        assertThat(personal.getUpdatedAt()).isNotNull();

        personal.setCondition(DeviceCondition.WORKING);
        devices.flush();
        assertThat(personal.getVersion()).isEqualTo(1L);
        var transition = json.readTree("""
                {"fields":["condition"],"previous":"UNKNOWN","current":"WORKING"}
                """);
        history.saveAndFlush(new DeviceHistory(personal, DeviceChangeType.CONDITION_CHANGED, user,
                transition, occurredAt));
        entityManager.clear();

        assertThat(devices.findByIdAndOwnerUserId(personal.getId(), user)).isPresent();
        assertThat(devices.findByIdAndOwnerUserId(personal.getId(), UUID.randomUUID())).isEmpty();
        assertThat(devices.findByIdAndOwnerUserId(shared.getId(), null)).isEmpty();
        assertThat(devices.findByIdAndOwnerOrganizationId(shared.getId(), organization)).isPresent();
        assertThat(devices.findPersonalDevices(user, DeviceStatus.ACTIVE, null, PageRequest.of(0, 1)))
                .extracting(Device::getId).containsExactly(personal.getId());
        assertThat(devices.findPersonalDevices(user, DeviceStatus.ACTIVE, DeviceCondition.UNKNOWN, PageRequest.of(0, 1)))
                .isEmpty();
        assertThat(devices.findOrganizationDevices(organization, DeviceStatus.ACTIVE, null, PageRequest.of(0, 1)))
                .extracting(Device::getId).containsExactly(shared.getId());
        assertThat(devices.findOrganizationDevices(organization, DeviceStatus.ACTIVE, DeviceCondition.WORKING,
                PageRequest.of(0, 1))).extracting(Device::getId).containsExactly(shared.getId());
        assertThat(devices.findOrganizationDevices(organization, DeviceStatus.ACTIVE, DeviceCondition.UNKNOWN,
                PageRequest.of(0, 1))).isEmpty();
        var entries = history.findPersonalHistory(personal.getId(), user, PageRequest.of(0, 10));
        assertThat(entries).extracting(entry -> entry.getId().getDeviceVersion()).containsExactly(1L, 0L);
        assertThat(entries.getContent().get(0).getChangedFields()).isEqualTo(transition);
        assertThat(entries.getContent().get(1).getOccurredAt()).isEqualTo(occurredAt);
        assertThat(history.findPersonalHistory(personal.getId(), UUID.randomUUID(), PageRequest.of(0, 10))).isEmpty();
        assertThat(history.findOrganizationHistory(personal.getId(), organization, PageRequest.of(0, 10))).isEmpty();
    }

    @Test
    void rejectsMissingHistoryActorBeforePersistence() {
        Device device = new Device(UUID.randomUUID(), null, "Laptop");
        var changes = json.createObjectNode();
        changes.putArray("fields").add("deviceType");
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        assertThatNullPointerException()
                .isThrownBy(() -> new DeviceHistory(device, DeviceChangeType.CREATED, null, changes, now))
                .withMessage("actorUserId must not be null");
    }

    @Test
    @Transactional
    void rejectsDuplicateHistoryEntryForTheSameVersion() {
        UUID user = UUID.randomUUID();
        Device device = devices.saveAndFlush(new Device(user, null, "Laptop"));
        var changes = json.createObjectNode();
        changes.putArray("fields").add("deviceType");
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        history.saveAndFlush(new DeviceHistory(device, DeviceChangeType.CREATED, user, changes, now));
        entityManager.clear();
        Device persisted = devices.getReferenceById(device.getId());

        assertThat(catchThrowableOfType(() -> history.saveAndFlush(
                new DeviceHistory(persisted, DeviceChangeType.CREATED, user, changes, now)),
                DataIntegrityViolationException.class)).isNotNull();
    }

    @Test
    @Transactional
    void rejectsStaleVersionOnFlush() {
        Device device = devices.saveAndFlush(new Device(UUID.randomUUID(), null, "Laptop"));
        jdbc.update("update devices set version = version + 1 where id = ?", device.getId());
        device.setDescription("Concurrent change");
        assertThat(catchThrowableOfType(devices::flush, OptimisticLockingFailureException.class)).isNotNull();
    }

    @Test
    void enforcesOwnershipCatalogsAndNonNegativeVersions() {
        String insert = """
                insert into devices (id, owner_user_id, owner_organization_id, device_type, condition, status,
                                     version, created_at, updated_at)
                values (?, ?, ?, 'Laptop', ?, ?, ?, now(), now())
                """;
        assertSqlState("23514", insert, UUID.randomUUID(), null, null, "UNKNOWN", "ACTIVE", 0);
        assertSqlState("23514", insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "UNKNOWN", "ACTIVE", 0);
        assertSqlState("23514", insert, UUID.randomUUID(), UUID.randomUUID(), null, "INVALID", "ACTIVE", 0);
        assertSqlState("23514", insert, UUID.randomUUID(), UUID.randomUUID(), null, "UNKNOWN", "INVALID", 0);
        assertSqlState("23514", insert, UUID.randomUUID(), UUID.randomUUID(), null, "UNKNOWN", "ACTIVE", -1);
    }

    @Test
    void enforcesHistoryForeignKeyAndJsonShape() {
        String insert = """
                insert into device_history (device_id, device_version, change_type, actor_user_id,
                                            changed_fields, occurred_at)
                values (?, 0, 'CREATED', ?, cast(? as jsonb), now())
                """;
        assertSqlState("23503", insert, UUID.randomUUID(), UUID.randomUUID(), "{\"fields\":[]}");
        assertSqlState("23514", insert, UUID.randomUUID(), UUID.randomUUID(), "{}");
        assertSqlState("23502", insert, UUID.randomUUID(), null, "{\"fields\":[]}");
    }

    @Test
    void omitsRejectedRowValuesFromJdbcErrorDetails() {
        String serial = "synthetic-serial-for-error-check";
        var failure = catchThrowableOfType(() -> jdbc.update("""
                insert into devices (id, device_type, serial_number, created_at, updated_at)
                values (?, 'Laptop', ?, now(), now())
                """, UUID.randomUUID(), serial), DataIntegrityViolationException.class);
        assertThat(failure).isNotNull();
        assertThat(failure.getMostSpecificCause().getMessage()).doesNotContain(serial);
    }

    @Test
    void servesHealthAndKeepsOtherPathsClosed() {
        for (String path : new String[]{"/actuator/health", "/actuator/health/readiness", "/actuator/health/liveness"}) {
            var response = http.getForEntity(path, JsonNode.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode body = response.getBody();
            assertThat(body).isNotNull();
            assertThat(body.path("status").asText()).isEqualTo("UP");
            assertThat(body.has("details")).isFalse();
            assertThat(body.has("components")).isFalse();
        }
        assertThat(http.getForEntity("/actuator/env", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        var unauthorized = http.getForEntity("/api/v1/devices", JsonNode.class);
        assertThat(unauthorized.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(unauthorized.getBody()).isNotNull();
        assertThat(unauthorized.getBody().path("error").path("code").asText()).isEqualTo("UNAUTHORIZED");
    }

    @Test
    void rolledBackRegistrationIsInvisibleToThePublisherAndLeavesNoEvent() throws Exception {
        UUID deviceId = transactions.execute(status -> {
            var device = service.createDevice(authenticatedIndividual(), null, registration());
            assertThat(eventId(device.id())).isNotNull();
            assertThat(CompletableFuture.supplyAsync(() -> transactions.execute(
                    reader -> outbox.lockNextPending().isEmpty())).join()).isTrue();
            status.setRollbackOnly();
            return device.id();
        });

        assertThat(devices.findById(deviceId)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM device_history WHERE device_id = ?", Integer.class,
                deviceId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM device_outbox WHERE device_id = ?", Integer.class,
                deviceId)).isZero();
    }

    @Test
    @Transactional
    @SuppressWarnings("unchecked")
    void exhaustedRegistrationBlocksOnlyItsDeviceUntilRecovery() {
        UUID actor = authenticatedIndividual();
        UUID device = service.createDevice(actor, null, registration()).id();
        UUID first = eventId(device);
        service.archiveDevice(device, actor);
        jdbc.update("UPDATE device_outbox SET attempts=9, next_attempt_at='-infinity' WHERE event_id=?", first);

        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(org.mockito.ArgumentMatchers.eq("device.registered.v1"),
                org.mockito.ArgumentMatchers.eq(device.toString()), org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new IllegalStateException("Producer unavailable"));
        new DeviceOutboxPublisher(outbox, kafka).publishNext();
        assertThat(jdbc.queryForObject("""
                SELECT attempts=10 AND next_attempt_at='infinity' AND published_at IS NULL
                FROM device_outbox WHERE event_id=?
                """, Boolean.class, first)).isTrue();

        UUID other = service.createDevice(actor, null, registration()).id();
        var unrelated = outbox.lockNextPending().orElseThrow();
        assertThat(unrelated.deviceId()).isEqualTo(other);
        outbox.markPublished(unrelated);
        assertThat(outbox.lockNextPending()).isEmpty();

        assertThat(jdbc.update("""
                UPDATE device_outbox SET attempts=0, next_attempt_at=CURRENT_TIMESTAMP
                WHERE event_id=? AND published_at IS NULL AND next_attempt_at='infinity'
                """, first)).isOne();
        var recovered = outbox.lockNextPending().orElseThrow();
        assertThat(recovered.eventId()).isEqualTo(first);
        outbox.markPublished(recovered);
        assertThat(outbox.lockNextPending().orElseThrow().topic()).isEqualTo("device.archived.v1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void failedSendRemainsPendingAndAcknowledgedRetryPublishesWithStableIdentity() throws Exception {
        UUID deviceId = service.createDevice(authenticatedIndividual(), null, registration()).id();
        UUID eventId = eventId(deviceId);
        try {
            String topic = "device.registered.v1";
            String payload = jdbc.queryForObject("SELECT payload::text FROM device_outbox WHERE event_id = ?",
                    String.class, eventId);
            var event = json.readTree(payload);
            assertThat(event.path("eventId").asText()).isEqualTo(eventId.toString());
            assertThat(event.path("data").path("deviceId").asText()).isEqualTo(deviceId.toString());
            assertThat(payload).doesNotContain("private-test-serial");

            KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
            when(kafka.send(topic, deviceId.toString(), payload))
                    .thenReturn(CompletableFuture.failedFuture(new org.apache.kafka.common.errors.TimeoutException()));
            var publisher = new DeviceOutboxPublisher(outbox, kafka);
            transactions.executeWithoutResult(status -> publisher.publishNext());
            assertThat(isPublished(eventId)).isFalse();
            assertThat(jdbc.queryForObject("SELECT attempts FROM device_outbox WHERE event_id = ?", Integer.class,
                    eventId)).isEqualTo(1);
            assertThat(transactions.execute(status -> outbox.lockNextPending()).isEmpty()).isTrue();

            jdbc.update("UPDATE device_outbox SET next_attempt_at = now() WHERE event_id = ?", eventId);
            when(kafka.send(topic, deviceId.toString(), payload)).thenAnswer(invocation -> {
                // A second replica sees the lock and cannot attempt this event before the broker ACK.
                var competing = CompletableFuture.supplyAsync(() -> transactions.execute(status ->
                        outbox.lockNextPending().isEmpty() && !isPublished(eventId)));
                assertThat(competing.get(5, TimeUnit.SECONDS)).isTrue();
                return CompletableFuture.completedFuture(mock(org.springframework.kafka.support.SendResult.class));
            });

            var restartedPublisher = new DeviceOutboxPublisher(outbox, kafka);
            transactions.executeWithoutResult(status -> restartedPublisher.publishNext());
            assertThat(isPublished(eventId)).isTrue();
            assertThat(eventId(deviceId)).isEqualTo(eventId);
            org.mockito.Mockito.verify(kafka, org.mockito.Mockito.times(2)).send(topic, deviceId.toString(), payload);
        } finally {
            cleanRegistration(deviceId);
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "DEVICE_TEST_KAFKA", matches = ".+")
    void realBrokerReceivesOnlyCommittedRegistrationAfterProducerRecovery(
            @Autowired KafkaTemplate<String, String> kafka) throws Exception {
        String broker = System.getenv("DEVICE_TEST_KAFKA");
        assertThat(broker).matches("(127\\.0\\.0\\.1|localhost):[0-9]+");
        String topic = "device.registered.v1";
        var options = java.util.Map.<String, Object>of("bootstrap.servers", broker,
                "enable.auto.commit", false, "default.api.timeout.ms", 10000);
        try (var consumer = new KafkaConsumer<>(options, new StringDeserializer(), new StringDeserializer())) {
            var partitions = consumer.partitionsFor(topic).stream()
                    .map(p -> new TopicPartition(topic, p.partition())).toList();
            assertThat(partitions).isNotEmpty();
            consumer.assign(partitions);
            consumer.endOffsets(partitions).forEach(consumer::seek);

            var publisher = new DeviceOutboxPublisher(outbox, kafka);
            UUID rolledBack = transactions.execute(tx -> {
                UUID id = service.createDevice(authenticatedIndividual(), null, registration()).id();
                CompletableFuture.runAsync(() -> transactions.executeWithoutResult(t -> publisher.publishNext())).join();
                tx.setRollbackOnly();
                return id;
            });
            UUID id = service.createDevice(authenticatedIndividual(), null, registration()).id();
            try {
                UUID event = eventId(id);
                var offline = new KafkaTemplate<>(kafka.getProducerFactory(), java.util.Map.of(
                        "bootstrap.servers", "127.0.0.1:1", "max.block.ms", 500));
                try {
                    var failing = new DeviceOutboxPublisher(outbox, offline);
                    transactions.executeWithoutResult(tx -> failing.publishNext());
                } finally {
                    offline.destroy();
                }
                assertThat(isPublished(event)).isFalse();
                assertThat(jdbc.queryForObject("SELECT attempts FROM device_outbox WHERE event_id = ?",
                        Integer.class, event)).isOne();
                org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> {
                    transactions.executeWithoutResult(tx -> publisher.publishNext());
                    return isPublished(event);
                });
                transactions.executeWithoutResult(tx -> publisher.publishNext());

                var ends = consumer.endOffsets(partitions);
                var received = new java.util.ArrayList<String>();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (partitions.stream().anyMatch(p -> consumer.position(p) < ends.get(p))) {
                    assertThat(System.nanoTime()).isLessThan(deadline);
                    for (var record : consumer.poll(java.time.Duration.ofMillis(250))) {
                        assertThat(record.value()).doesNotContain(rolledBack.toString());
                        assertThat(record.key()).isEqualTo(id.toString());
                        var payload = json.readTree(record.value());
                        assertThat(payload.at("/data/deviceId").asText()).isEqualTo(id.toString());
                        received.add(payload.path("eventId").asText());
                    }
                }
                assertThat(received).containsExactly(event.toString());
            } finally {
                cleanRegistration(id);
            }
        }
    }

    @Test
    void rejectedOutboxInsertRollsBackDeviceAndHistory() {
        UUID owner = authenticatedIndividual();
        // Shadow only this connection's outbox. PostgreSQL also rolls back the temporary DDL.
        var failure = catchThrowableOfType(() -> transactions.executeWithoutResult(tx -> {
            jdbc.execute("""
                    CREATE TEMP TABLE device_outbox
                    (LIKE public.device_outbox INCLUDING DEFAULTS, CONSTRAINT reject_event CHECK (false))
                    ON COMMIT DROP
                    """);
            service.createDevice(owner, null, registration());
        }), DataIntegrityViolationException.class);
        assertThat(failure).isNotNull();
        assertThat(failure.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                cause -> assertThat(cause.getSQLState()).isEqualTo("23514"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM devices WHERE owner_user_id = ?",
                Integer.class, owner)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM device_history WHERE actor_user_id = ?",
                Integer.class, owner)).isZero();
    }

    private void cleanRegistration(UUID deviceId) {
        jdbc.update("DELETE FROM device_outbox WHERE device_id = ?", deviceId);
        jdbc.update("DELETE FROM device_history WHERE device_id = ?", deviceId);
        jdbc.update("DELETE FROM devices WHERE id = ?", deviceId);
    }

    private UUID eventId(UUID deviceId) {
        return jdbc.queryForObject("SELECT event_id FROM device_outbox WHERE device_id = ?", UUID.class, deviceId);
    }

    private boolean isPublished(UUID eventId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT published_at IS NOT NULL FROM device_outbox WHERE event_id = ?", Boolean.class, eventId));
    }

    private static UUID authenticatedIndividual() {
        UUID actor = UUID.randomUUID();
        var principal = new DevicePrincipal(actor, "owner@example.test", "INDIVIDUAL");
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, java.util.List.of()));
        SecurityContextHolder.setContext(context);
        return actor;
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    private static DeviceCreateRequest registration() {
        return new DeviceCreateRequest("Laptop", null, null, "private-test-serial", null, null);
    }

    private void assertSqlState(String expectedState, String sql, Object... arguments) {
        var failure = catchThrowableOfType(() -> jdbc.update(sql, arguments), DataIntegrityViolationException.class);
        assertThat(failure).isNotNull();
        assertThat(failure.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                sqlException -> assertThat(sqlException.getSQLState()).isEqualTo(expectedState));
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Set " + name + " for Device integration tests");
        }
        return value;
    }
}
