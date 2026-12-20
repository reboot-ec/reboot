package com.reboot.device.repository;

import com.reboot.device.model.OutboxMessage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Optional;

@Repository
public class OutboxRepository {

    private final JdbcTemplate jdbc;

    public OutboxRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(OutboxMessage message, OffsetDateTime occurredAt) {
        jdbc.update("""
                INSERT INTO device_outbox (event_id, device_id, topic, payload, occurred_at)
                VALUES (?, ?, ?, CAST(? AS jsonb), ?)
                """, message.eventId(), message.deviceId(), message.topic(), message.payload(), occurredAt);
    }

    public Optional<OutboxMessage> lockNextPending() {
        return jdbc.query("""
                SELECT event_id, device_id, topic, payload, attempts
                FROM device_outbox pending
                WHERE published_at IS NULL AND next_attempt_at <= CURRENT_TIMESTAMP
                  AND NOT EXISTS (
                      SELECT 1 FROM device_outbox prior
                      WHERE prior.device_id = pending.device_id AND prior.published_at IS NULL
                        -- Registration is the only event without a device version.
                        AND COALESCE(prior.payload #> '{data,deviceVersion}', '-1'::jsonb)
                          < COALESCE(pending.payload #> '{data,deviceVersion}', '-1'::jsonb))
                ORDER BY next_attempt_at, occurred_at, event_id
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, number) -> new OutboxMessage(
                row.getObject("event_id", java.util.UUID.class), row.getObject("device_id", java.util.UUID.class),
                row.getString("topic"), row.getString("payload"), row.getInt("attempts")))
                .stream().findFirst();
    }

    public void markPublished(OutboxMessage message) {
        jdbc.update("UPDATE device_outbox SET published_at = clock_timestamp() WHERE event_id = ?", message.eventId());
    }

    public void retryLater(OutboxMessage message) {
        int delaySeconds = Math.min(300, 1 << Math.min(message.attempts(), 9));
        jdbc.update("""
                UPDATE device_outbox
                SET attempts = LEAST(attempts, 2147483646) + 1,
                    next_attempt_at = CASE WHEN attempts >= 9 THEN 'infinity'::timestamptz
                        ELSE clock_timestamp() + (? * INTERVAL '1 second') END
                WHERE event_id = ?
                """, delaySeconds, message.eventId());
    }
}
