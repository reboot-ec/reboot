package com.reboot.donation;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name="donation.outbox-enabled",havingValue="true")
class OutboxPublisher {
    private final JdbcTemplate db;
    private final KafkaTemplate<String,String> kafka;

    OutboxPublisher(JdbcTemplate db, KafkaTemplate<String,String> kafka) {
        this.db = db;
        this.kafka = kafka;
    }

    record Message(UUID event, UUID key, String payload, int failures) {}

    // A retrying or exhausted head remains unpublished and blocks successors.
    Message claim(UUID lease) {
        return db.query("""
                with head as (
                    select e.event_id from donation_outbox e where e.published_at is null and e.exhausted_at is null
                      and e.next_attempt_at<=now() and not exists (
                        select 1 from donation_outbox prior where prior.donation_id=e.donation_id
                        and prior.version<e.version and prior.published_at is null)
                    order by e.next_attempt_at,e.occurred_at limit 1 for update skip locked
                )
                update donation_outbox e set lease=?,next_attempt_at=now()+interval '60 seconds'
                from head where head.event_id=e.event_id returning e.*
                """,(r,i) -> new Message(r.getObject("event_id",UUID.class),r.getObject("donation_id",UUID.class),
                r.getString("payload"),r.getInt("attempts")),lease).stream().findFirst().orElse(null);
    }

    @Scheduled(fixedDelayString="${donation.outbox-poll-ms:250}")
    void publish() {
        UUID lease = UUID.randomUUID();
        Message message = claim(lease);
        if (message==null) return;
        long start = System.nanoTime();
        try (var ignored = org.slf4j.MDC.putCloseable("requestId",UUID.randomUUID().toString())) {
            try {
                kafka.send(DonationStore.TOPIC,message.key().toString(),message.payload()).get(12,TimeUnit.SECONDS);
            } catch (Exception failure) {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                int updated = db.update("""
                        update donation_outbox set attempts=attempts+1,lease=null,error_code='BROKER_UNCONFIRMED',
                          next_attempt_at=now()+make_interval(secs=>least(300,power(2,attempts))),
                          exhausted_at=case when attempts>=9 then now() end
                        where event_id=? and lease=? and published_at is null
                        """,message.event(),lease);
                if (updated==1) {
                    Signals.count("outbox","failure");
                    if (message.failures()>=9) Signals.alert("outbox","EXHAUSTED");
                }
                return;
            }
            if (db.update("""
                    update donation_outbox set published_at=clock_timestamp(),lease=null,error_code=null
                    where event_id=? and lease=? and published_at is null
                    """,message.event(),lease)==1) Signals.count("outbox","published");
        } finally {
            io.micrometer.core.instrument.Metrics.timer("donation.outbox.latency")
                    .record(System.nanoTime()-start,TimeUnit.NANOSECONDS);
        }
    }
}
