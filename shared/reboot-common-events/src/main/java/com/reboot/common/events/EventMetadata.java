package com.reboot.common.events;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.OffsetDateTime;
import java.util.UUID;

public final class EventMetadata {
    private EventMetadata() {}

    public static void write(ObjectNode event, UUID id, String type, OffsetDateTime occurredAt) {
        event.put("eventId", id.toString());
        event.put("eventType", type);
        event.put("occurredAt", occurredAt.toInstant().toString());
    }
}
