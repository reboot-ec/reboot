package com.reboot.recycling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "recycling.outbox-enabled", havingValue = "true")
class OutboxPublisher {
    private final JdbcTemplate db;
    private final KafkaTemplate<String, String> kafka;

    OutboxPublisher(JdbcTemplate db, KafkaTemplate<String, String> kafka) {
        this.db = db;
        this.kafka = kafka;
    }

    record Message(UUID event, UUID aggregate, String payload, int attempts) {}

    Message claim(UUID lease) {
        return db.query("""
                with head as (
                    select e.id from recycling_outbox e
                    where e.processed_at is null and e.exhausted_at is null
                      and (e.next_attempt_at is null or e.next_attempt_at<=now())
                      and not exists (select 1 from recycling_outbox prior
                        where prior.aggregate_id=e.aggregate_id
                          and prior.aggregate_version<e.aggregate_version
                          and prior.processed_at is null)
                    order by e.next_attempt_at nulls first,e.created_at,e.id
                    limit 1 for update skip locked
                )
                update recycling_outbox e set next_attempt_at=now()+interval '60 seconds'
                from head where e.id=head.id
                returning e.*
                """, (row, index) -> new Message(row.getObject("id", UUID.class),
                row.getObject("aggregate_id", UUID.class), row.getString("payload"), row.getInt("attempts")))
                .stream().findFirst().orElse(null);
    }

    @Scheduled(fixedDelayString = "${recycling.outbox-poll-ms:500}")
    void publish() {
        UUID lease = UUID.randomUUID();
        Message message = claim(lease);
        if (message == null) return;
        try {
            kafka.send(RecyclingStore.TOPIC, message.aggregate().toString(), message.payload())
                    .get(12, TimeUnit.SECONDS);
            if (db.update("""
                    update recycling_outbox set processed_at=clock_timestamp(),next_attempt_at=null
                    where id=? and processed_at is null
                    """, message.event()) == 1) {
                Signals.countPublished();
            }
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            int updated = db.update("""
                    update recycling_outbox set attempts=attempts+1,
                      next_attempt_at=now()+make_interval(secs=>least(300,power(2,attempts))),
                      exhausted_at=case when attempts>=9 then now() end
                    where id=? and processed_at is null
                    """, message.event());
            if (updated == 1) Signals.countOutboxFailure();
        }
    }
}
