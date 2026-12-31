package com.reboot.device.dto;

import com.reboot.device.model.DeviceCondition;
import com.reboot.device.model.DeviceStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.OffsetDateTime;
import java.util.UUID;

@Schema(description = "Device details. Serial number and ownership identifiers are not exposed.")
public record DeviceResponse(
        UUID id,
        String deviceType,
        String brand,
        String model,
        String description,
        DeviceCondition condition,
        DeviceStatus status,
        Long version,
        long ownershipRevision,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
