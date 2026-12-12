package com.reboot.device.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Pattern;

@Schema(description = "Partial device details update. Null fields are left unchanged.")
public record DeviceUpdateRequest(
        @Size(min = 1, max = 60) @Pattern(regexp = "(?s).*\\S.*") String deviceType,
        @Size(max = 100) @Pattern(regexp = "(?s).*\\S.*") String brand,
        @Size(max = 100) @Pattern(regexp = "(?s).*\\S.*") String model,
        @Size(max = 128) @Pattern(regexp = "(?s).*\\S.*") String serialNumber,
        @Size(max = 2000) @Pattern(regexp = "(?s).*\\S.*") String description) {
}
