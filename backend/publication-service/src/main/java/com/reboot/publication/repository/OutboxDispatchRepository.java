package com.reboot.publication.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class OutboxDispatchRepository {

    private final JdbcTemplate jdbc;

    public OutboxDispatchRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record OutboxMessage(java.util.UUID eventId, java.util.UUID publicationId,
                                String topic, String payload, int attempts) {}

    public Optional<OutboxMessage> lockNextPending() {
        return jdbc.query("""
                SELECT event_id, publication_id, topic, payload, attempts
                FROM publication_outbox pending
                WHERE published_at IS NULL AND next_attempt_at <= CURRENT_TIMESTAMP
                  AND NOT EXISTS (
                      SELECT 1 FROM publication_outbox prior
                      WHERE prior.publication_id = pending.publication_id
                        AND prior.published_at IS NULL AND prior.dispatch_order < pending.dispatch_order)
                ORDER BY next_attempt_at, dispatch_order
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, number) -> new OutboxMessage(
                row.getObject("event_id", java.util.UUID.class), row.getObject("publication_id", java.util.UUID.class),
                row.getString("topic"), row.getString("payload"), row.getInt("attempts")))
                .stream().findFirst();
    }

    public void markPublished(OutboxMessage message, String topic) {
        jdbc.update("UPDATE publication_outbox SET topic = ?, published_at = clock_timestamp() WHERE event_id = ?",
                topic, message.eventId());
    }

    public void retryLater(OutboxMessage message) {
        int delaySeconds = Math.min(300, 1 << Math.min(message.attempts(), 9));
        jdbc.update("""
                UPDATE publication_outbox
                SET attempts = LEAST(attempts, 2147483646) + 1,
                    next_attempt_at = CASE WHEN attempts >= 9 THEN 'infinity'::timestamptz
                        ELSE clock_timestamp() + (? * INTERVAL '1 second') END
                WHERE event_id = ?
                """, delaySeconds, message.eventId());
    }
}
