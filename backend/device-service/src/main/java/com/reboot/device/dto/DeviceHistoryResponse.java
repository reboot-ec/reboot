package com.reboot.device.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.reboot.device.model.DeviceChangeType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.OffsetDateTime;
import java.util.UUID;

@Schema(description = "Audited device change")
public record DeviceHistoryResponse(
        UUID deviceId,
        Long deviceVersion,
        DeviceChangeType changeType,
        UUID actorUserId,
        JsonNode changedFields,
        OffsetDateTime occurredAt) {
}
