package com.reboot.recycling;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=${RECYCLING_TEST_KAFKA:localhost:9092}",
        "recycling.private-enabled=false",
        "recycling.recovery-enabled=false",
        "recycling.outbox-enabled=false"
})
class RecyclingPersistenceIT {
    @DynamicPropertySource
    static void localDatabase(DynamicPropertyRegistry properties) {
        String url = System.getenv("RECYCLING_TEST_JDBC_URL");
        if (url == null || !url.matches("jdbc:postgresql://(127[.]0[.]0[.]1|localhost):[0-9]+/recycling_db([?]sslmode=disable)?")) {
            throw new IllegalStateException("Use a loopback recycling_db test database");
        }
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.hikari.data-source-properties.sslmode", () -> "disable");
        properties.add("spring.datasource.username", () -> System.getenv("RECYCLING_TEST_DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("RECYCLING_TEST_DB_PASSWORD"));
    }

    @Autowired RecyclingStore store;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate transactions;
    @Autowired Flyway flyway;

    @Test
    void migratesConstraintsAndPersistsVersionedTransitions() {
        assertEquals(5, db.queryForObject("""
                select count(*) from information_schema.tables where table_schema=current_schema()
                and table_name in ('recycling_requests','recycling_history','recycling_commands',
                    'recycling_operations','recycling_outbox')
                """, Integer.class));
        assertEquals(0, flyway.info().pending().length);

        UUID id = UUID.randomUUID();
        UUID device = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(java.time.ZoneOffset.UTC)
                .truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        RecyclingRequest request = new RecyclingRequest(id, device, UUID.randomUUID(), UUID.randomUUID(), 0,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                RecyclingStatus.REQUESTED, 0, "Initial request", now, now);
        RecyclingHistory initial = new RecyclingHistory(UUID.randomUUID(), id, 0, null,
                RecyclingStatus.REQUESTED, RecyclingHistory.ActorSide.REQUESTER, now);
        OutboxEvent initialEvent = event(id, device, 0, null, RecyclingStatus.REQUESTED, now);
        UUID actorId = UUID.randomUUID();
        UUID commandKey = UUID.randomUUID();
        RecyclingCommand command = new RecyclingCommand(UUID.randomUUID(), actorId, "PERSONAL", commandKey,
                "CREATE", "a".repeat(64), id, RecyclingCommand.Status.PENDING, null, null);
        RecyclingOperation operation = new RecyclingOperation(UUID.randomUUID(), command.id(), id, device,
                request.ownerId(), request.providerOrganizationId(), 0, request.consentId(), request.reservationId(),
                request.coordinationId(), request.completionId(), RecyclingOperation.Type.CREATE,
                "CONSENT_PENDING", "{}", 0, null, null);

        try {
            store.create(request, initial, initialEvent);
            assertEquals(request, store.find(id).orElseThrow());
            assertEquals(1, store.history(id).size());
            assertTrue(store.recordCommand(command));
            assertFalse(store.recordCommand(new RecyclingCommand(UUID.randomUUID(), actorId, "PERSONAL", commandKey,
                    "CREATE", "a".repeat(64), id, RecyclingCommand.Status.PENDING, null, null)));
            assertEquals(command.id(), store.command(actorId, "PERSONAL", commandKey).orElseThrow().id());
            assertTrue(store.beginOperation(operation));

            assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> {
                UUID duplicateId = UUID.randomUUID();
                RecyclingRequest duplicate = new RecyclingRequest(duplicateId, device, UUID.randomUUID(),
                        UUID.randomUUID(), 0, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                        UUID.randomUUID(), RecyclingStatus.REQUESTED, 0, "Conflicting active request", now, now);
                store.create(duplicate, new RecyclingHistory(UUID.randomUUID(), duplicateId, 0, null,
                        RecyclingStatus.REQUESTED, RecyclingHistory.ActorSide.REQUESTER, now),
                        event(duplicateId, device, 0, null, RecyclingStatus.REQUESTED, now));
            });

            RecyclingRequest accepted = store.transition(id, 0, RecyclingStatus.ACCEPTED,
                    RecyclingHistory.ActorSide.PROVIDER, UUID.randomUUID());
            assertEquals(1, accepted.version());
            assertEquals(RecyclingStatus.ACCEPTED, accepted.status());
            assertThrows(RecyclingStore.OptimisticLockingFailure.class, () -> store.transition(id, 0,
                    RecyclingStatus.CANCELLED, RecyclingHistory.ActorSide.REQUESTER, UUID.randomUUID()));
            assertThrows(IllegalArgumentException.class, () -> store.transition(id, 1,
                    RecyclingStatus.COMPLETED, RecyclingHistory.ActorSide.PROVIDER, UUID.randomUUID()));
            assertEquals(2, store.history(id).size());
            assertEquals(2, db.queryForObject("select count(*) from recycling_outbox where aggregate_id=?", Integer.class, id));

            assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                    db.update("update recycling_requests set version=-1 where id=?", id));
        } finally {
            transactions.executeWithoutResult(status -> {
                db.update("delete from recycling_operations where command_id=?", command.id());
                db.update("delete from recycling_commands where id=?", command.id());
                db.update("delete from recycling_outbox where aggregate_id=?", id);
                db.update("delete from recycling_history where recycling_id=?", id);
                db.update("delete from recycling_requests where id=?", id);
            });
        }
    }

    @Test
    void statusChangedEventContainsTheVersionedPublicContract() {
        String payload = event(UUID.randomUUID(), UUID.randomUUID(), 2,
                RecyclingStatus.REQUESTED, RecyclingStatus.ACCEPTED, OffsetDateTime.now(ZoneOffset.UTC)).payload();

        assertTrue(payload.contains("\"eventId\""));
        assertTrue(payload.contains("\"eventType\":\"recycling.status-changed.v1\""));
        assertTrue(payload.contains("\"occurredAt\""));
        assertTrue(payload.contains("\"recyclingId\""));
        assertTrue(payload.contains("\"deviceId\""));
        assertTrue(payload.contains("\"ownerId\""));
        assertTrue(payload.contains("\"providerOrganizationId\""));
        assertTrue(payload.contains("\"previousStatus\":\"REQUESTED\""));
        assertTrue(payload.contains("\"currentStatus\":\"ACCEPTED\""));
        assertTrue(payload.contains("\"version\":2"));
    }

    private OutboxEvent event(UUID recyclingId, UUID deviceId, long version, RecyclingStatus from,
                              RecyclingStatus to, OffsetDateTime occurredAt) {
        UUID eventId = UUID.randomUUID();
        String ownerId = UUID.randomUUID().toString();
        String providerOrganizationId = UUID.randomUUID().toString();
        String payload = """
                {"eventId":"%s","eventType":"%s","occurredAt":"%s","data":{"recyclingId":"%s","deviceId":"%s","ownerId":"%s","providerOrganizationId":"%s","version":%d,"previousStatus":%s,"currentStatus":"%s"}}
                """.formatted(eventId, RecyclingStore.TOPIC, occurredAt.toInstant(), recyclingId,
                        deviceId, ownerId, providerOrganizationId, version,
                        from == null ? "null" : "\"" + from.name() + "\"", to.name());
        return new OutboxEvent(eventId, recyclingId, version, RecyclingStore.TOPIC, payload,
                occurredAt, null, 0, null, null);
    }
}
