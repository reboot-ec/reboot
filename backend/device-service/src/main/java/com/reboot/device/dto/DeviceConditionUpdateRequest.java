package com.reboot.device.dto;

import com.reboot.device.model.DeviceCondition;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(description = "Device condition update")
public record DeviceConditionUpdateRequest(
        @NotNull @Schema(example = "PARTIALLY_WORKING") DeviceCondition condition) {
}
