package com.reboot.device.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "Standard API error response")
public record ApiErrorResponse(@Schema(description = "Error payload") ErrorBody error) {

    @Schema(description = "Error details")
    public record ErrorBody(
            @Schema(example = "VALIDATION_FAILED") String code,
            @Schema(example = "Request validation failed.") String message,
            List<String> details,
            String requestId) {
    }
}
