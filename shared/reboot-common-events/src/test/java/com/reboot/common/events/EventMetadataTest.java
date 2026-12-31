package com.reboot.common.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EventMetadataTest {
    @Test
    void preservesOutboxIdVersionedTypeUtcPrecisionAndNestedData() {
        var event = new ObjectMapper().createObjectNode();
        var id = UUID.randomUUID();
        EventMetadata.write(event, id, "device.registered.v1",
                OffsetDateTime.parse("2026-05-01T07:30:00.123-05:00"));
        event.putObject("data").put("deviceId", "example");
        assertEquals("""
                {"eventId":"%s","eventType":"device.registered.v1","occurredAt":"2026-05-01T12:30:00.123Z","data":{"deviceId":"example"}}
                """.strip().formatted(id), event.toString());
    }
}
