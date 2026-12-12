package com.reboot.device.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Standard successful API response")
public record ApiResponse<T>(
        @Schema(description = "Response payload") T data,
        @Schema(description = "Response metadata") ApiMeta meta) {
}
