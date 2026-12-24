package com.reboot.donation;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.UUID;

import static com.reboot.donation.Donation.Status.*;
import static com.reboot.donation.DonationService.*;
import static com.reboot.donation.DonationService.Action.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"donation.private-enabled=false","donation.recovery-enabled=false",
        "donation.outbox-enabled=false","donation.cursor-secret=local-integration-only-32-chars-minimum",
        "spring.kafka.bootstrap-servers=${DONATION_TEST_KAFKA:localhost:9092}"})
class DonationPersistenceIT {
    @DynamicPropertySource
    static void local(DynamicPropertyRegistry properties) {
        String url = System.getenv("DONATION_TEST_JDBC_URL");
        if (url==null || !url.matches("jdbc:postgresql://(127[.]0[.]0[.]1|localhost):[0-9]+/donation_db([?]sslmode=disable)?"))
            throw new IllegalStateException("Use a loopback donation_db test database");
        properties.add("spring.datasource.url",()->url);
        properties.add("spring.datasource.hikari.data-source-properties.sslmode",()->"disable");
        properties.add("spring.datasource.username",()->System.getenv("DONATION_TEST_DB_USER"));
        properties.add("spring.datasource.password",()->System.getenv("DONATION_TEST_DB_PASSWORD"));
    }

    @Autowired DonationService service;
    @Autowired DonationStore store;
    @Autowired DonationQueries queries;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate transactions;
    @Autowired Flyway flyway;
    @MockBean Directory directory;
    @MockBean DeviceClient device;
    @MockBean PublicationClient publication;
    private final Actor donor = new Actor(UUID.randomUUID(),null);
    private final Actor writer = new Actor(UUID.randomUUID(),UUID.randomUUID());
    private final Donation.Listing listing = new Donation.Listing(UUID.randomUUID(),UUID.randomUUID(),donor.userId(),3,1);
    private final Request request = new Request(listing.publicationId(),"School lab");

    @BeforeEach
    void parties() {
        when(directory.profile(donor.userId())).thenReturn(new Profile("ACTIVE","VERIFIED","INDIVIDUAL",false));
        when(directory.profile(writer.userId())).thenReturn(new Profile("ACTIVE","VERIFIED","ORGANIZATIONAL",false));
        when(directory.membership(any())).thenReturn(new Membership("INSTITUTION","ACTIVE","ACTIVE","OWNER"));
        when(directory.activeInstitution(any())).thenReturn(true);
        when(publication.eligibleDonation(listing.publicationId())).thenReturn(Optional.of(listing));
        when(device.eligible(listing)).thenReturn(true);
    }

    @AfterEach
    void clean() {
        transactions.executeWithoutResult(tx -> {
            UUID key = listing.deviceId();
            db.update("delete from donation_operation where device_id=?",key);
            for (String table : java.util.List.of("donation_command","donation_outbox","donation_history"))
                db.update("delete from "+table+" where donation_id in (select id from donation where device_id=?)",key);
            db.update("delete from donation where device_id=?",key);
        });
    }

    @Test
    void flywayAndCommittedReplayPreserveOriginalVersionAndOneEventPerTransition() {
        assertEquals("1",flyway.info().current().getVersion().getVersion());
        assertEquals("donation_db",db.queryForObject("select current_database()",String.class));
        UUID key = UUID.randomUUID();
        Donation first = service.create(writer,key,request);
        Command reject = new Command(UUID.randomUUID(),donor,first.id(),REJECT,1);
        assertEquals(REJECTED,service.execute(reject).status());
        assertEquals(REJECTED,service.execute(reject).status());
        assertEquals(first,service.create(writer,key,request));
        assertEquals(DonationService.Error.KEY_REUSED,assertThrows(Failure.class,()->service.create(writer,key,
                new Request(listing.publicationId(),"Different"))).code);
        assertEquals(java.util.List.of(1L,2L),db.queryForList("""
                select h.version from donation_history h join donation_outbox e using(donation_id,version)
                where donation_id=? and e.payload->'data'->>'toStatus'=h.to_status order by h.version
                """,Long.class,first.id()));
        assertEquals(2L,queries.detail(first).version());
    }

    @Test
    void localFailureRollsBackDonationHistoryAndOutboxTogether() {
        UUID id = UUID.randomUUID();
        Donation d = new Donation(id,listing,writer.organizationId(),writer.userId(),"Lab",REQUESTED,1);
        Event event = new Event(UUID.randomUUID(),id,1,null,REQUESTED,null);
        assertThrows(org.springframework.dao.DuplicateKeyException.class,()->transactions.executeWithoutResult(tx -> {
            store.save(d);
            store.history(event,writer.userId());
            store.append(event);
            store.append(event);
        }));
        assertEquals(0,db.queryForObject("select count(*) from donation where id=?",Integer.class,id));
        assertEquals(0,db.queryForObject("select count(*) from donation_history where donation_id=?",Integer.class,id));
        assertEquals(0,db.queryForObject("select count(*) from donation_outbox where donation_id=?",Integer.class,id));
    }

    @Test
    void pendingAttemptFencesContenderAndResumesWithStoredBinding() {
        Donation first = service.create(writer,UUID.randomUUID(),request);
        Actor other = new Actor(writer.userId(),UUID.randomUUID());
        Donation second = service.create(other,UUID.randomUUID(),request);
        Command accept = new Command(UUID.randomUUID(),donor,first.id(),ACCEPT,1);
        doAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(store.operation(listing.deviceId()).isPresent());
            return null;
        }).when(device).reserve(any(),eq(donor));
        assertEquals(REQUESTED,service.execute(accept).status());
        Attempt a = store.operation(listing.deviceId()).orElseThrow().attempt();
        assertEquals(DonationService.Error.OPERATION_PENDING,assertThrows(Failure.class,
                ()->service.execute(new Command(UUID.randomUUID(),donor,second.id(),ACCEPT,1))).code);
        when(device.active(a)).thenReturn(true);
        when(publication.held(a)).thenReturn(false,true);
        assertEquals(ACCEPTED,service.execute(accept).status());
        verify(device,times(1)).reserve(a,donor);
        verify(publication).hold(a);
        assertEquals(REJECTED,store.find(second.id()).status());
        assertEquals(1,queries.page(writer,null,10,null).items().size());
        assertEquals(2,queries.page(donor,null,10,null).items().size());
        String cursor = queries.page(donor,null,1,null).nextCursor();
        assertNotNull(cursor);
        assertThrows(Failure.class,()->queries.page(writer,null,1,cursor));
    }

    @Test
    void receiptIntentAndClosedProofSurviveLostTransferReply() {
        Donation first = service.create(writer,UUID.randomUUID(),request);
        when(device.active(any())).thenReturn(true);
        when(publication.held(any())).thenReturn(true);
        service.execute(new Command(UUID.randomUUID(),donor,first.id(),ACCEPT,1));
        service.execute(new Command(UUID.randomUUID(),donor,first.id(),DELIVER,2));
        Attempt a = store.operation(listing.deviceId()).orElseThrow().attempt();
        when(publication.closed(a)).thenReturn(Optional.of(new Closure(a,java.time.Instant.now())));
        Command receipt = new Command(UUID.randomUUID(),writer,first.id(),CONFIRM_RECEIPT,3);
        when(device.transfer(any(),eq(writer))).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(db.queryForObject("""
                    select phase='TRANSFERRING' and closure_proof->>'state'='CLOSED'
                    and receipt_actor_id=? and transfer_id=? from donation_operation where attempt_id=?
                    """,Boolean.class,writer.userId(),invocation.<Transfer>getArgument(0).transferId(),a.attemptId()));
            return Optional.empty();
        });
        assertEquals(DELIVERED,service.execute(receipt).status());
        UUID transferId = store.operation(listing.deviceId()).orElseThrow().transferId();
        Transfer t = new Transfer(transferId,a);
        when(device.lookup(t)).thenReturn(Optional.of(new Proof(t,"COMMITTED",1,2,java.time.Instant.now())));
        assertEquals(COMPLETED,service.reconcile(first.id()).status());
        assertEquals(COMPLETED,service.execute(receipt).status());
        verify(device,times(1)).transfer(t,writer);
        verify(device,never()).release(any());
        assertEquals(4,db.queryForObject("select count(*) from donation_outbox where donation_id=?",
                Integer.class,first.id()));
    }

    @Test
    void abandonedAcceptanceReleasesBeforeAllowingAFreshKey() {
        Donation first = service.create(writer,UUID.randomUUID(),request);
        Command accept = new Command(UUID.randomUUID(),donor,first.id(),ACCEPT,1);
        assertEquals(REQUESTED,service.execute(accept).status());
        Attempt a = store.operation(listing.deviceId()).orElseThrow().attempt();
        db.update("update donation_operation set created_at=now()-interval '6 minutes' where attempt_id=?",a.attemptId());
        when(device.released(a)).thenReturn(true);
        when(publication.released(a)).thenReturn(true);
        new Recovery(db,service,store).poll();
        assertTrue(store.operation(listing.deviceId()).isEmpty());
        assertThrows(Failure.class,()->service.execute(accept));
        verify(device,times(1)).reserve(a,donor);
        when(device.active(any())).thenReturn(true);
        when(publication.held(any())).thenReturn(true);
        assertEquals(ACCEPTED,service.execute(new Command(UUID.randomUUID(),donor,first.id(),ACCEPT,1)).status());
        assertNotEquals(a,store.operation(listing.deviceId()).orElseThrow().attempt());
    }

    @Test
    void unpublishedHeadBlocksLaterVersionAndRetryKeepsTheSamePayload() {
        Donation first = service.create(writer,UUID.randomUUID(),request);
        service.execute(new Command(UUID.randomUUID(),donor,first.id(),REJECT,1));
        var publisher = new OutboxPublisher(db,mock(org.springframework.kafka.core.KafkaTemplate.class));
        transactions.executeWithoutResult(tx -> {
            db.update("update donation_outbox set next_attempt_at='-infinity' where donation_id=?",first.id());
            var head = publisher.claim(UUID.randomUUID());
            assertEquals(first.id(),head.key());
            assertTrue(db.queryForObject("select version=1 from donation_outbox where event_id=?",Boolean.class,head.event()));
            assertNull(publisher.claim(UUID.randomUUID()));
            db.update("update donation_outbox set next_attempt_at='-infinity' where event_id=?",head.event());
            assertEquals(head,publisher.claim(UUID.randomUUID()));
            db.update("update donation_outbox set exhausted_at=now(),next_attempt_at='-infinity' where event_id=?",head.event());
            assertNull(publisher.claim(UUID.randomUUID()));
            tx.setRollbackOnly();
        });
    }
}
