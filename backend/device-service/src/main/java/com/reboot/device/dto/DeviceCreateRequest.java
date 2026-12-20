package com.reboot.device.dto;

import com.reboot.device.model.DeviceCondition;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Details for creating a device. Ownership comes from the authenticated user.")
public record DeviceCreateRequest(
        @NotBlank @Size(max = 60) @Schema(example = "Laptop") String deviceType,
        @Size(max = 100) @Schema(example = "Example brand") String brand,
        @Size(max = 100) @Schema(example = "Model X") String model,
        @Size(max = 128) @Schema(description = "Private serial number") String serialNumber,
        @Size(max = 2000) String description,
        @Schema(description = "Defaults to UNKNOWN when omitted") DeviceCondition condition) {
}
