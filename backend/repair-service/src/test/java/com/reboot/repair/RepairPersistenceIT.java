package com.reboot.repair;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

import static com.reboot.repair.RepairCreation.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${REPAIR_TEST_JDBC_URL}",
        "spring.datasource.username=${REPAIR_TEST_DB_USER}",
        "spring.datasource.password=${REPAIR_TEST_DB_PASSWORD}",
        "spring.kafka.bootstrap-servers=${REPAIR_TEST_KAFKA:localhost:9092}",
        "repair.jobs=false", "reservation.subject=test-service"
})
class RepairPersistenceIT {
    @Autowired RepairService service;
    @Autowired RepairRepository intents;
    @org.springframework.boot.test.mock.mockito.SpyBean Outbox outbox;
    @Autowired JdbcTemplate db;
    @Autowired Recovery recovery;
    @MockBean org.springframework.kafka.core.KafkaTemplate<String, String> kafka;
    @MockBean Directory directory;
    @MockBean DeviceClient device;
    private final UUID owner = UUID.randomUUID();
    private final UUID key = UUID.randomUUID();
    private final Api.Create input = new Api.Create(UUID.randomUUID(), UUID.randomUUID(), "Screen");
    private final Jwt jwt = Jwt.withTokenValue("test").header("alg", "HS256").subject(owner.toString()).build();

    @BeforeEach
    void setup() {
        when(directory.profile(jwt)).thenReturn(new RepairAccess.Actor(owner, "INDIVIDUAL", "VERIFIED", null));
        when(directory.scoped(eq(jwt), any(), isNull())).thenAnswer(i -> i.getArgument(1));
        when(device.acquire(any(), anyString())).thenAnswer(i -> new Reservation(i.getArgument(0), "ACTIVE"));
        when(device.lookup(any())).thenAnswer(i -> new Reservation(i.getArgument(0), "ACTIVE"));
    }

    @Test
    void replayAndChangedInputT17() {
        var first = service.create(jwt, key, input);
        assertTrue(first.created());
        var replay = service.create(jwt, key, input);
        assertFalse(replay.created());
        assertEquals(first.detail(), replay.detail());
        verify(device, times(1)).acquire(any(), anyString());
        var changed = new Api.Create(input.deviceId(), input.providerOrganizationId(), "Other");
        assertEquals("IDEMPOTENCY_CONFLICT", assertThrows(RepairException.class,
                () -> service.create(jwt, key, changed)).getCode());
        counts(first.detail().id(), 1);
    }

    @Test
    void outboxFailureRollsBackCancellationT09() {
        var id = service.create(jwt, key, input).detail().id();
        doThrow(new org.springframework.dao.DuplicateKeyException("injected"))
                .when(outbox).append(eq(id), any(), any(), any());
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () ->
                service.change(jwt, id, null, RepairAccess.Action.CANCEL, new Api.Version(1L)));
        counts(id, 1);
        assertEquals(1L, db.queryForObject("select version from repair_requests where id=?", Long.class, id));
        assertFalse(db.queryForObject("select release_pending from repair_creation_intents where repair_id=?",
                Boolean.class, id));
    }

    @Test
    void lostAcknowledgmentAndTerminalCleanupT16() {
        when(device.acquire(any(), anyString())).thenThrow(new RepairException("DEPENDENCY_UNAVAILABLE"));
        var id = service.create(jwt, key, input).detail().id();
        verify(device).lookup(any());
        service.change(jwt, id, null, RepairAccess.Action.CANCEL, new Api.Version(1L));
        when(device.release(any())).thenAnswer(i -> new Reservation(i.getArgument(0), "RELEASED"));
        recovery.run();
        verify(device).release(argThat(binding -> id.equals(binding.operationId())));
        assertFalse(db.queryForObject("select release_pending from repair_creation_intents where repair_id=?",
                Boolean.class, id));
        counts(id, 2);
    }

    @Test
    void abandonedIntentCannotFinalizeT17() {
        when(device.acquire(any(), anyString())).thenThrow(new RepairException("DEPENDENCY_UNAVAILABLE"));
        when(device.lookup(any())).thenThrow(new RepairException("DEPENDENCY_UNAVAILABLE"));
        assertEquals("CREATION_PENDING", assertThrows(RepairException.class,
                () -> service.create(jwt, key, input)).getCode());
        db.update("update repair_creation_intents set created_at=now()-interval '1 hour' where requester_id=?", owner);
        when(device.release(any())).thenAnswer(i -> new Reservation(i.getArgument(0), "CANCELLED"));
        recovery.run();
        verify(device).release(argThat(binding -> owner.equals(binding.requesterId())));
        assertEquals("CREATION_ABANDONED", assertThrows(RepairException.class,
                () -> service.create(jwt, key, input)).getCode());
        assertEquals(0, db.queryForObject("select count(*) from repair_requests where owner_user_id=?", Integer.class, owner));
    }

    @Test
    void interruptedIntentChecksExistingGrantBeforeRepeatingPutT17() {
        var pending = intents.begin(owner, key, input).intent();
        var created = service.create(jwt, key, input);
        assertEquals(pending.id(), created.detail().id());
        verify(device).lookup(pending.binding());
        verify(device, never()).acquire(any(), anyString());
        counts(pending.id(), 1);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void exhaustedHeadBlocksNextVersionAndPreservesPayloadT12() {
        var id = service.create(jwt, key, input).detail().id();
        service.change(jwt, id, null, RepairAccess.Action.CANCEL, new Api.Version(1L));
        db.update("update repair_outbox set attempts=9,next_attempt_at=now()-interval '1 day' where repair_id=? and version=1", id);
        String original = db.queryForObject("select payload::text from repair_outbox where repair_id=? and version=1",
                String.class, id);
        when(kafka.send(Outbox.TOPIC, id.toString(), original))
                .thenReturn(java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("broker")))
                .thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
        assertTrue(outbox.publishOne());
        assertEquals(1, db.queryForObject("select count(*) from repair_outbox where repair_id=? and exhausted_at is not null",
                Integer.class, id));
        db.update("update repair_outbox set next_attempt_at=now()-interval '2 days' where repair_id=? and version=2", id);
        outbox.publishOne();
        verify(kafka, times(1)).send(eq(Outbox.TOPIC), eq(id.toString()), anyString());
        db.update("update repair_outbox set exhausted_at=null, attempts=0,next_attempt_at=now()-interval '3 days' where repair_id=? and version=1", id);
        assertTrue(outbox.publishOne());
        verify(kafka, times(2)).send(Outbox.TOPIC, id.toString(), original);
        assertTrue(db.queryForObject("select published_at is not null from repair_outbox where repair_id=? and version=1",
                Boolean.class, id));
    }

    private void counts(UUID id, int expected) {
        for (String table : new String[]{"repair_status_history", "repair_outbox"}) {
            assertEquals(expected, db.queryForObject("select count(*) from " + table + " where repair_id=?", Integer.class, id));
        }
    }
}
