package com.reboot.publication.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

@Schema(description = "Fields to update on an editable draft. Null fields are left unchanged.")
public record PublicationUpdateRequest(
        @Size(max = 150) String title,
        @Size(max = 10000) String description,
        @Size(max = 64) String category,
        @Pattern(regexp = "WORKING|DAMAGED|PARTIALLY_WORKING|UNKNOWN") String deviceCondition,
        @Size(max = 128) String location,
        @PositiveOrZero @Digits(integer = 10, fraction = 2) BigDecimal price,
        @Pattern(regexp = "[A-Z]{3}") String currency,
        java.util.UUID deviceId) {
}
