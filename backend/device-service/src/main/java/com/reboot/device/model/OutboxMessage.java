package com.reboot.device.model;

import java.util.UUID;

public record OutboxMessage(UUID eventId, UUID deviceId, String topic, String payload, int attempts) {
    public static final String DEVICE_REGISTERED = "device.registered.v1";
}
