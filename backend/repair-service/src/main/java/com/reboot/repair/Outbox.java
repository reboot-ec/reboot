package com.reboot.repair;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.reboot.common.events.EventMetadata;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
class Outbox {
    static final String TOPIC = "repair.status-changed.v1";
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> kafka;
    private final Signals signals;
    private final int limit;

    Outbox(JdbcTemplate db, TransactionTemplate tx, KafkaTemplate<String, String> kafka,
           Signals signals, @Value("${repair.outbox.attempts:10}") int limit) {
        this.db = db;
        this.tx = tx;
        this.kafka = kafka;
        this.signals = signals;
        this.limit = limit;
    }

    void append(UUID id, Repair.Status from, Repair next, OffsetDateTime now) {
        UUID eventId = UUID.randomUUID();
        var event = JsonNodeFactory.instance.objectNode();
        EventMetadata.write(event, eventId, TOPIC, now);
        event.putObject("data").put("repairId", id.toString()).put("version", next.version())
                .put("fromStatus", from == null ? null : from.name()).put("toStatus", next.status().name());
        db.update("""
                insert into repair_outbox(event_id,repair_id,version,payload,created_at)
                values (?,?,?,cast(? as jsonb),?)
                """, eventId, id, next.version(), event.toString(), now);
    }

    private record Event(UUID id, UUID repair, String payload, int attempts) {}

    boolean publishOne() {
        return Boolean.TRUE.equals(tx.execute(status -> {
            var rows = db.query("""
                    select * from repair_outbox e
                    where published_at is null and exhausted_at is null and next_attempt_at<=now()
                    and not exists (select 1 from repair_outbox prior where prior.repair_id=e.repair_id
                        and prior.version<e.version and prior.published_at is null)
                    order by next_attempt_at,created_at limit 1 for update of e skip locked
                    """, (rs, n) -> new Event(rs.getObject("event_id", UUID.class),
                    rs.getObject("repair_id", UUID.class), rs.getString("payload"), rs.getInt("attempts")));
            if (rows.isEmpty()) return false;
            Event event = rows.get(0);
            try {
                kafka.send(TOPIC, event.repair().toString(), event.payload()).get(12, TimeUnit.SECONDS);
            } catch (Exception failure) {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                boolean exhausted = event.attempts() + 1 >= limit;
                db.update("""
                        update repair_outbox set attempts=attempts+1,
                            next_attempt_at=clock_timestamp()+? * interval '1 second',
                            exhausted_at=case when ? then clock_timestamp() end where event_id=?
                        """, Recovery.delay(event.attempts()), exhausted, event.id());
                signals.event("outbox", exhausted ? "exhausted" : "retry");
                return true;
            }
            db.update("update repair_outbox set published_at=clock_timestamp() where event_id=?", event.id());
            return true;
        }));
    }
}
