package com.reboot.recycling;

import java.time.OffsetDateTime;
import java.util.UUID;

record OutboxEvent(UUID id, UUID aggregateId, long aggregateVersion, String eventType, String payload,
                   OffsetDateTime createdAt, OffsetDateTime processedAt, int attempts,
                   OffsetDateTime nextAttemptAt, OffsetDateTime exhaustedAt) {
}
