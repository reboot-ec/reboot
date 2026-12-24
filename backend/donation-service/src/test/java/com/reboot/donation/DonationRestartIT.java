package com.reboot.donation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.*;
import java.util.*;

import static com.reboot.donation.Donation.Status.*;
import static com.reboot.donation.DonationService.*;
import static com.reboot.donation.DonationService.Action.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"donation.private-enabled=false","donation.recovery-enabled=false",
        "donation.outbox-enabled=false","spring.kafka.bootstrap-servers=${DONATION_TEST_KAFKA}"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DonationRestartIT {
    @DynamicPropertySource
    static void local(DynamicPropertyRegistry registry) {
        DonationPersistenceIT.local(registry);
        assertTrue(System.getenv("DONATION_TEST_KAFKA").matches("(localhost|127[.]0[.]0[.]1):[0-9]+"));
    }

    @Autowired DonationService service;
    @Autowired DonationStore store;
    @Autowired JdbcTemplate db;
    @Autowired KafkaTemplate<String,String> kafka;
    @Autowired ObjectMapper json;
    @MockBean Directory directory;
    @MockBean DeviceClient device;
    @MockBean PublicationClient publication;
    private UUID id;
    private Transfer transfer;
    private DonationService previous;
    private List<UUID> initialIds;

    @Test @Order(1) @DirtiesContext
    void loseTransferReplyWithBrokerUnreachable() {
        previous = service;
        Actor owner = new Actor(UUID.randomUUID(),null);
        Actor writer = new Actor(UUID.randomUUID(),UUID.randomUUID());
        var listing = new Donation.Listing(UUID.randomUUID(),UUID.randomUUID(),owner.userId(),2,1);
        when(directory.profile(owner.userId())).thenReturn(new Profile("ACTIVE","VERIFIED","INDIVIDUAL",false));
        when(directory.profile(writer.userId())).thenReturn(new Profile("ACTIVE","VERIFIED","ORGANIZATIONAL",false));
        when(directory.membership(writer)).thenReturn(new Membership("INSTITUTION","ACTIVE","ACTIVE","OWNER"));
        when(directory.activeInstitution(writer.organizationId())).thenReturn(true);
        when(publication.eligibleDonation(listing.publicationId())).thenReturn(Optional.of(listing));
        when(device.eligible(listing)).thenReturn(true);
        when(device.active(any())).thenReturn(true);
        when(publication.held(any())).thenReturn(true);
        id = service.create(writer,UUID.randomUUID(),new Request(listing.publicationId(),"Lab")).id();
        service.execute(new Command(UUID.randomUUID(),owner,id,ACCEPT,1));
        service.execute(new Command(UUID.randomUUID(),owner,id,DELIVER,2));
        Attempt a = store.operation(listing.deviceId()).orElseThrow().attempt();
        when(publication.closed(a)).thenReturn(Optional.of(new Closure(a,Instant.now())));
        assertEquals(DELIVERED,service.execute(new Command(UUID.randomUUID(),writer,id,CONFIRM_RECEIPT,3)).status());
        transfer = new Transfer(store.operation(listing.deviceId()).orElseThrow().transferId(),a);
        verify(device).transfer(transfer,writer);
        initialIds = ids();
        assertEquals(3,initialIds.size());
        var offline = new DefaultKafkaProducerFactory<String,String>(
                Map.of("bootstrap.servers","127.0.0.1:1","max.block.ms",500),new StringSerializer(),new StringSerializer());
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        try {
            new Signals(db).bindTo(meters);
            io.micrometer.core.instrument.Metrics.addRegistry(meters);
            try {
                new OutboxPublisher(db,new KafkaTemplate<>(offline)).publish();
                assertEquals(3,meters.get("donation.outbox.pending").gauge().value());
                assertEquals(1,meters.get("donation.outbox").tag("outcome","failure").counter().count());
            } finally {
                io.micrometer.core.instrument.Metrics.removeRegistry(meters);
            }
        } finally {
            meters.close();
            offline.destroy();
        }
        assertTrue(db.queryForObject("""
                select attempts=1 and published_at is null and error_code='BROKER_UNCONFIRMED'
                from donation_outbox where event_id=?
                """,Boolean.class,initialIds.get(0)));
        db.update("update donation_outbox set next_attempt_at=now()+interval '1 hour' where event_id=?",initialIds.get(0));
        assertNull(new OutboxPublisher(db,kafka).claim(UUID.randomUUID()));
    }

    private List<UUID> ids() {
        return db.queryForList("select event_id from donation_outbox where donation_id=? order by version",UUID.class,id);
    }

    @Test @Order(2)
    void recoverProofAndDrainInVersionOrderAfterRestart() throws Exception {
        assertNotSame(previous,service);
        when(device.lookup(transfer)).thenReturn(Optional.of(new Proof(transfer,"COMMITTED",1,2,Instant.now())));
        db.update("update donation_operation set next_attempt_at=now() where donation_id=?",id);
        new Recovery(db,service,store).poll();
        assertEquals(COMPLETED,store.find(id).status());
        verify(device).lookup(transfer);
        verify(device,never()).transfer(any(),any());
        verify(device,never()).release(any());
        assertTrue(db.queryForObject("""
                select phase='DONE' and closure_proof->>'state'='CLOSED'
                and transfer_proof->>'outcome'='COMMITTED' and transfer_id=?
                from donation_operation where donation_id=?
                """,Boolean.class,transfer.transferId(),id));
        var expected = ids();
        assertEquals(4,expected.size());
        assertEquals(initialIds,expected.subList(0,3));
        db.update("update donation_outbox set next_attempt_at=now() where donation_id=?",id);
        var publisher = new OutboxPublisher(db,kafka);
        expected.forEach(ignored -> publisher.publish());
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        try {
            new Signals(db).bindTo(meters);
            assertEquals(0,meters.get("donation.outbox.pending").gauge().value());
        } finally {
            meters.close();
        }
        assertEquals(4,db.queryForObject("select count(*) from donation_outbox where donation_id=? and published_at is not null",
                Integer.class,id));
        var seen = new LinkedHashMap<UUID,String>();
        var states = List.of("REQUESTED","ACCEPTED","DELIVERED","COMPLETED");
        try (var consumer = new KafkaConsumer<String,String>(Map.of("bootstrap.servers",System.getenv("DONATION_TEST_KAFKA"),
                "group.id",UUID.randomUUID().toString(),"auto.offset.reset","earliest","enable.auto.commit",false,
                "default.api.timeout.ms",5000),new StringDeserializer(),new StringDeserializer())) {
            consumer.subscribe(List.of("donation.status-changed.v1"));
            long deadline = System.nanoTime()+Duration.ofSeconds(25).toNanos();
            while (seen.size()<4 && System.nanoTime()<deadline) {
                for (var record : consumer.poll(Duration.ofMillis(500))) {
                    if (!id.toString().equals(record.key())) continue;
                    var event = json.readTree(record.value());
                    UUID key = UUID.fromString(event.required("eventId").asText());
                    String prior = seen.putIfAbsent(key,record.value());
                    if (prior!=null) { assertEquals(prior,record.value()); continue; }
                    assertEquals(record.topic(),event.required("eventType").asText());
                    assertEquals(ZoneOffset.UTC,OffsetDateTime.parse(event.required("occurredAt").asText()).getOffset());
                    var data = event.required("data");
                    assertEquals(4,data.size());
                    assertEquals(record.key(),data.required("donationId").asText());
                    assertEquals(seen.size(),data.required("version").asInt());
                    assertEquals(seen.size()==1?null:states.get(seen.size()-2),data.required("fromStatus").textValue());
                    assertEquals(states.get(seen.size()-1),data.required("toStatus").asText());
                }
            }
        }
        assertEquals(expected,List.copyOf(seen.keySet()));
    }

    @AfterAll
    void cleanup() {
        if (id==null) return;
        for (String table : List.of("donation_operation","donation_command","donation_outbox","donation_history"))
            db.update("delete from "+table+" where donation_id=?",id);
        db.update("delete from donation where id=?",id);
    }
}
