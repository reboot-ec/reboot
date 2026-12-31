package com.reboot.repair;

import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import java.util.UUID;
import java.time.Duration;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "spring.datasource.url=${REPAIR_TEST_JDBC_URL}",
        "spring.datasource.username=${REPAIR_TEST_DB_USER}",
        "spring.datasource.password=${REPAIR_TEST_DB_PASSWORD}",
        "spring.kafka.bootstrap-servers=${REPAIR_TEST_KAFKA:localhost:9092}",
        "repair.jobs=false", "reservation.subject=test-service"
})
class RepairServiceIT {
    @Autowired Signals signals;
    @Autowired RepairRepository repository;

    @Autowired Outbox outbox;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Value("${spring.kafka.bootstrap-servers}") String broker;

    @Test
    void acknowledgedSendSurvivesLocalRollbackT12T13() throws Exception {
        var owner = UUID.randomUUID();
        var intent = repository.begin(owner,UUID.randomUUID(),
                new Api.Create(UUID.randomUUID(),UUID.randomUUID(),"Private")).intent();
        var id = intent.id();
        repository.finish(intent,new Repair(Repair.Status.REQUESTED,1,null));
        repository.update(repository.get(id),new RepairAccess.Actor(owner,"INDIVIDUAL","VERIFIED",null),
                RepairAccess.Action.CANCEL,new Api.Version(1L));
        db.update("update repair_outbox set next_attempt_at=now()-interval '7 days' where repair_id=?",id);
        // Isolate a producer from the broker without interrupting other suites.
        var factory = new DefaultKafkaProducerFactory<String,String>(
                java.util.Map.of("bootstrap.servers","127.0.0.1:1","max.block.ms",500,
                        "key.serializer",StringSerializer.class,
                        "value.serializer",StringSerializer.class));
        try {
            var disconnected = new Outbox(db,tx,new KafkaTemplate<>(factory),signals,10);
            assertTrue(disconnected.publishOne());
            assertEquals(0,published(id));
            assertTrue(db.queryForObject(
                    "select attempts=1 and exhausted_at is null and next_attempt_at>created_at "
                            + "from repair_outbox where repair_id=? and version=1",Boolean.class,id));
        } finally {
            factory.destroy();
        }
        db.update("update repair_outbox set next_attempt_at=now()-interval '7 days' where repair_id=?",id);
        var props = new java.util.Properties();
        props.put("bootstrap.servers",broker);
        props.put("enable.auto.commit","false");
        props.put("auto.offset.reset","earliest");
        var partition = new TopicPartition(Outbox.TOPIC,0);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        try (var reader = new KafkaConsumer<>(props,
                new StringDeserializer(),
                new StringDeserializer())) {
            reader.assign(java.util.List.of(partition));
            reader.seekToEnd(java.util.List.of(partition));
            reader.position(partition,Duration.ofSeconds(15));
            tx.executeWithoutResult(status -> {
                assertTrue(outbox.publishOne());
                assertEquals(1,published(id));
                status.setRollbackOnly();
            });
            assertEquals(0,published(id));
            assertTrue(outbox.publishOne());
            assertTrue(outbox.publishOne());
            assertEquals(2,published(id));
            var records = new java.util.ArrayList<String>();
            long deadline = System.nanoTime()+Duration.ofSeconds(20).toNanos();
            while (records.size()<3 && System.nanoTime()<deadline) {
                for (var record : reader.poll(Duration.ofMillis(300))) {
                    if (id.toString().equals(record.key())) records.add(record.value());
                }
            }
            assertEquals(3,records.size());
            assertEquals(records.get(0),records.get(1));
            var ids = new java.util.HashSet<UUID>();
            for (int version=1;version<=2;version++) {
                var event = json.readTree(records.get(version));
                var eventId = UUID.fromString(event.required("eventId").asText());
                assertTrue(ids.add(eventId));
                assertEquals(db.queryForObject(
                        "select event_id from repair_outbox where repair_id=? and version=?",UUID.class,id,version),eventId);
                assertEquals(Outbox.TOPIC,event.required("eventType").asText());
                java.time.Instant.parse(event.required("occurredAt").asText());
                var data = event.required("data");
                assertEquals(id.toString(),data.required("repairId").asText());
                assertEquals(version,data.required("version").asInt());
                assertEquals(version==1 ? null : "REQUESTED",data.required("fromStatus").asText(null));
                assertEquals(version==1 ? "REQUESTED" : "CANCELLED",data.required("toStatus").asText());
                assertFalse(records.get(version).contains("Private"));
            }
        }
    }

    private int published(UUID id) {
        return db.queryForObject("select count(*) from repair_outbox where repair_id=? and published_at is not null",
                Integer.class,id);
    }

    @Test
    void contextLoads() {
        org.junit.jupiter.api.Assertions.assertNotNull(repository);
    }
}
