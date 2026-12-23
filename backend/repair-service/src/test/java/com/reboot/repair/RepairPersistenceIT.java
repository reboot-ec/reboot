package com.reboot.repair;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.system.CapturedOutput;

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

    @Autowired Signals signals;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;

    private final UUID shop = input.providerOrganizationId();
    private final Jwt provider = Jwt.withTokenValue("provider").header("alg","HS256").subject("provider").build();

    private Api.Detail quoted() {
        var actor = new RepairAccess.Actor(UUID.randomUUID(),"ORGANIZATIONAL","VERIFIED",
                new RepairAccess.Membership(shop,"ADMIN"));
        when(directory.profile(provider)).thenReturn(actor);
        when(directory.scoped(provider,actor,shop)).thenReturn(actor);
        var id = service.create(jwt,key,input).detail().id();
        return service.change(provider,id,shop,RepairAccess.Action.QUOTE,new Api.Offer(1L,"Cable","1.25","USD"));
    }

    private List<String> race(Callable<?> a, Callable<?> b)
            throws Exception {
        var threads = java.util.concurrent.Executors.newFixedThreadPool(2);
        var ready = new java.util.concurrent.CyclicBarrier(2);
        try {
            var results = new java.util.ArrayList<java.util.concurrent.Future<String>>();
            for (var operation : List.of(a,b)) {
                results.add(threads.submit(() -> {
                    ready.await(5,TimeUnit.SECONDS);
                    try {
                        var result = operation.call();
                        return result instanceof Api.Result r && !r.created() ? "REPLAY" : "OK";
                    } catch (RepairException e) {
                        assertEquals(409,e.status());
                        return e.getCode();
                    }
                }));
            }
            var outcomes = new java.util.ArrayList<String>();
            for (var result : results) outcomes.add(result.get(10,TimeUnit.SECONDS));
            return outcomes.stream().sorted().toList();
        } finally {
            threads.shutdownNow();
        }
    }

    @Test
    void competingShopsT04() throws Exception {
        var other = new Api.Create(input.deviceId(),UUID.randomUUID(),"Other");
        assertEquals(List.of("ACTIVE_REPAIR","OK"),race(() -> service.create(jwt,key,input),
                () -> service.create(jwt,UUID.randomUUID(),other)));
        counts(db.queryForObject("select id from repair_requests where device_id=?",UUID.class,input.deviceId()),1);
    }

    @Test
    void simultaneousKeysT17() throws Exception {
        assertEquals(List.of("OK","REPLAY"),race(() -> service.create(jwt,key,input),
                () -> service.create(jwt,key,input)));
        var replay = service.create(jwt,key,input);
        assertFalse(replay.created());
        counts(replay.detail().id(),1);
    }

    @ParameterizedTest
    @ValueSource(booleans={true,false})
    void competingDecisionsT05(boolean start) throws Exception {
        var offer = quoted();
        var id = offer.id();
        var decision = new Api.Decision(2L,offer.quote().id());
        var current = new Api.Version(3L);
        if (start) service.change(jwt,id,null,RepairAccess.Action.ACCEPT,decision);
        var results = start
                ? race(() -> service.change(provider,id,shop,RepairAccess.Action.START,current),
                       () -> service.change(jwt,id,null,RepairAccess.Action.CANCEL,current))
                : race(() -> service.change(jwt,id,null,RepairAccess.Action.ACCEPT,decision),
                       () -> service.change(jwt,id,null,RepairAccess.Action.REJECT,decision));
        assertEquals(List.of("OK","VERSION_CONFLICT"),results);
        assertEquals("VERSION_CONFLICT",assertThrows(RepairException.class,
                () -> service.change(jwt,id,null,RepairAccess.Action.REJECT,decision)).getCode());
        assertEquals(offer.quote(),intents.get(id).detail().quote());
        counts(id,start ? 4 : 3);
    }

    @Test
    void migratedConstraintsT09() {
        var id = quoted().id();
        var second = intents.begin(owner,UUID.randomUUID(),input).intent();
        assertTrue(db.queryForObject("select count(*)>0 from flyway_schema_history where success",Boolean.class));
        constraint("23502","update repair_requests set owner_user_id=null where id=?",id);
        constraint("23505","update repair_creation_intents set idempotency_key=? where repair_id=?",key,second.id());
        constraint("23505","update repair_creation_intents set reservation_id=? where repair_id=?",
                intents.current(id).binding().reservationId(),second.id());
        constraint("23505","insert into repair_quotes select ?,repair_id,author_user_id,work,amount,currency,created_at "
                + "from repair_quotes where repair_id=?",UUID.randomUUID(),id);
        constraint("23505","insert into repair_status_history select * from repair_status_history where repair_id=?",id);
        constraint("23503","update repair_status_history set repair_id=? where repair_id=? and version=2",UUID.randomUUID(),id);
        counts(id,2);
    }

    private void constraint(String state, String query, Object... args) {
        var error = assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> db.update(query,args));
        assertEquals(state,((java.sql.SQLException)error.getMostSpecificCause()).getSQLState());
    }

    @Test
    void abandonedDuringAcquisitionT16() {
        doAnswer(call -> {
            Binding b = call.getArgument(0);
            new Recovery(db,device,signals,0,10).run();
            return new Reservation(b,"ACTIVE");
        }).when(device).acquire(any(),anyString());
        when(device.release(any())).thenAnswer(call -> new Reservation(call.getArgument(0),"CANCELLED"));
        assertEquals("CREATION_ABANDONED",assertThrows(RepairException.class,() -> service.create(jwt,key,input)).getCode());
        var intent = intents.find(owner,key);
        verify(device).release(intent.binding());
        counts(intent.id(),0);
        assertEquals("ABANDONED",intent.outcome());
    }

    @Test
    void restartAfterFailedReleaseT16() {
        var id = service.create(jwt,key,input).detail().id();
        var binding = intents.current(id).binding();
        service.change(jwt,id,null,RepairAccess.Action.CANCEL,new Api.Version(1L));
        when(device.release(any())).thenAnswer(i -> new Reservation(i.getArgument(0),"RELEASED"));
        doThrow(Dependencies.unavailable()).when(device).release(binding);
        doThrow(new RepairException("NOT_FOUND")).when(device).lookup(binding);
        recovery.run();
        assertTrue(db.queryForObject("select release_pending and attempts=1 and next_attempt_at is not null "
                + "from repair_creation_intents where repair_id=?",Boolean.class,id));
        db.update("update repair_creation_intents set next_attempt_at=now() where repair_id=?",id);
        doReturn(new Reservation(binding,"RELEASED")).when(device).lookup(binding);
        new Recovery(db,device,signals,300,10).run();
        verify(device,times(2)).release(binding);
        assertTrue(db.queryForObject("select not release_pending and closed_at is not null "
                + "from repair_creation_intents where repair_id=?",Boolean.class,id));
        counts(id,2);
    }

    @Test
    void suspendedBeforeAcceptanceT11() {
        var offer = quoted();
        doThrow(new RepairException("INELIGIBLE_SHOP")).when(directory).shop(jwt,shop);
        assertEquals(422,assertThrows(RepairException.class,() -> service.change(jwt,offer.id(),null,
                RepairAccess.Action.ACCEPT,new Api.Decision(2L,offer.quote().id()))).status());
        assertEquals(offer,intents.get(offer.id()).detail());
        counts(offer.id(),2);
        service.change(jwt,offer.id(),null,RepairAccess.Action.CANCEL,new Api.Version(2L));
        counts(offer.id(),3);
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(OutputCaptureExtension.class)
    void correlatedOutcomesT10(CapturedOutput output) {
        var committed = meters.counter("repair.transitions","action","CREATE","outcome","committed");
        var failed = meters.counter("repair.transitions","action","CANCEL","outcome","unavailable");
        double before = committed.count(), errors = failed.count();
        try (var ignored = org.slf4j.MDC.putCloseable("requestId","repair-observation")) {
            var id = service.create(jwt,key,input).detail().id();
            when(device.lookup(any())).thenThrow(new RepairException("NOT_FOUND"));
            assertEquals("RESERVATION_INCONSISTENT",assertThrows(RepairException.class,
                    () -> service.change(jwt,id,null,RepairAccess.Action.CANCEL,new Api.Version(1L))).getCode());
            counts(id,1);
            assertEquals(1,intents.get(id).repair().version());
        }
        assertEquals(before+1,committed.count());
        assertEquals(errors+1,failed.count());
        assertTrue(output.getAll().contains("service=repair action=CREATE outcome=committed code=OK durationMs="));
        assertTrue(output.getAll().contains("action=CANCEL outcome=unavailable code=RESERVATION_INCONSISTENT"));
        assertTrue(output.getAll().contains("requestId=repair-observation"));
        assertFalse(output.getAll().contains(input.problem()));
    }

    @Test
    void tiedRequesterPagesAndFilterBindingT08() {
        var first = service.create(jwt,key,input).detail();
        var second = service.create(jwt,UUID.randomUUID(),new Api.Create(UUID.randomUUID(),shop,"Other")).detail();
        db.update("update repair_requests set created_at=now() where owner_user_id=?",owner);
        var reader = new RepairService(intents,directory,device,signals,UUID.randomUUID().toString());
        try {
            var page = reader.list(jwt,Api.Side.REQUESTER,null,Repair.Status.REQUESTED,1,null);
            assertNotNull(page.nextCursor());
            var tail = reader.list(jwt,Api.Side.REQUESTER,null,Repair.Status.REQUESTED,1,page.nextCursor());
            assertNull(tail.nextCursor());
            var ids = List.of(page.items().get(0).id(),tail.items().get(0).id());
            assertEquals(java.util.Set.of(first.id(),second.id()),java.util.Set.copyOf(ids));
            assertTrue(ids.get(0).toString().compareTo(ids.get(1).toString()) > 0);
            assertEquals(400,assertThrows(RepairException.class,
                    () -> reader.list(jwt,Api.Side.REQUESTER,null,null,1,page.nextCursor())).status());
        } finally {
            reader.shutdown();
        }
    }

    @Test
    void exhaustedReleaseAndManualResumptionT18() {
        var id = service.create(jwt,key,input).detail().id();
        var binding = intents.current(id).binding();
        service.change(jwt,id,null,RepairAccess.Action.CANCEL,new Api.Version(1L));
        when(device.release(any())).thenAnswer(i -> new Reservation(i.getArgument(0),"RELEASED"));
        doThrow(Dependencies.unavailable()).when(device).release(binding);
        db.update("update repair_creation_intents set attempts=9 where repair_id=?",id);
        recovery.run();
        recovery.run();
        verify(device,times(1)).release(binding);
        assertTrue(db.queryForObject("select release_pending and attempts=10 and next_attempt_at is null "
                + "from repair_creation_intents where repair_id=?",Boolean.class,id));
        doReturn(new Reservation(binding,"RELEASED")).when(device).release(binding);
        db.update("update repair_creation_intents set attempts=0,next_attempt_at=now() where repair_id=?",id);
        recovery.run();
        assertTrue(db.queryForObject("select not release_pending and closed_at is not null "
                + "from repair_creation_intents where repair_id=?",Boolean.class,id));
        counts(id,2);
    }

    @Test
    void inconsistentAcquisitionIsQuarantinedT18() {
        when(device.acquire(any(),anyString())).thenThrow(new RepairException("RESERVATION_INCONSISTENT"));
        assertEquals(503,assertThrows(RepairException.class,() -> service.create(jwt,key,input)).status());
        var intent = intents.find(owner,key);
        assertEquals("ABANDONED",intent.outcome());
        assertTrue(db.queryForObject("select release_pending and next_attempt_at is null "
                + "and last_error_code='RESERVATION_INCONSISTENT' from repair_creation_intents where repair_id=?",
                Boolean.class,intent.id()));
        counts(intent.id(),0);
        verify(device,never()).release(intent.binding());
    }

    @Test
    void suspendedDuringWorkAndRestorationT11() {
        var offer = quoted();
        var id = offer.id();
        service.change(jwt,id,null,RepairAccess.Action.ACCEPT,new Api.Decision(2L,offer.quote().id()));
        var work = service.change(provider,id,shop,RepairAccess.Action.START,new Api.Version(3L));
        var actor = directory.profile(provider);
        doThrow(new RepairException("INELIGIBLE_SHOP")).when(directory).scoped(provider,actor,shop);
        assertEquals(422,assertThrows(RepairException.class,() -> service.change(provider,id,shop,
                RepairAccess.Action.COMPLETE,new Api.Version(4L))).status());
        assertEquals(work,intents.get(id).detail());
        counts(id,4);
        doReturn(actor).when(directory).scoped(provider,actor,shop);
        service.change(provider,id,shop,RepairAccess.Action.COMPLETE,new Api.Version(4L));
        assertEquals("ACTIVE_REPAIR",assertThrows(RepairException.class,
                () -> service.create(jwt,UUID.randomUUID(),input)).getCode());
        counts(id,5);
        service.change(jwt,id,null,RepairAccess.Action.CONFIRM,new Api.Version(5L));
        when(device.release(any())).thenAnswer(i -> new Reservation(i.getArgument(0),"RELEASED"));
        recovery.run();
        verify(device).release(intents.current(id).binding());
        assertTrue(service.create(jwt,UUID.randomUUID(),input).created());
    }

    @Test
    void failedCreationCommitResumesAfterWorkerReplacementT17() {
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("interrupted"))
                .doCallRealMethod().when(outbox).append(any(),isNull(),any(),any());
        assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,() -> service.create(jwt,key,input));
        var pending = intents.find(owner,key);
        counts(pending.id(),0);
        assertEquals("PENDING",pending.outcome());
        var restarted = new RepairService(intents,directory,device,signals,UUID.randomUUID().toString());
        try {
            assertEquals(pending.id(),restarted.create(jwt,key,input).detail().id());
            verify(device,times(1)).acquire(eq(pending.binding()),anyString());
            verify(device).lookup(pending.binding());
            counts(pending.id(),1);
        } finally {
            restarted.shutdown();
        }
    }

    private void counts(UUID id, int expected) {
        for (String table : new String[]{"repair_status_history", "repair_outbox"}) {
            assertEquals(expected, db.queryForObject("select count(*) from " + table + " where repair_id=?", Integer.class, id));
        }
    }
}
