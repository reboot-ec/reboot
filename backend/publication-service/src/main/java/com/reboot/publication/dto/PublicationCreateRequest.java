package com.reboot.publication.dto;

import com.reboot.publication.model.PublicationType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

@Schema(description = "Create a personal or organization draft. A device is required to publish. Owner identity comes from the authenticated user.")
public record PublicationCreateRequest(
        UUID deviceId,
        UUID organizationId,
        @NotNull PublicationType publicationType,
        @Size(max = 150) String title,
        @Size(max = 10000) String description,
        @Size(max = 64) String category,
        @Pattern(regexp = "WORKING|DAMAGED|PARTIALLY_WORKING|UNKNOWN") String deviceCondition,
        @Size(max = 128) String location,
        @PositiveOrZero @Digits(integer = 10, fraction = 2) BigDecimal price,
        @Pattern(regexp = "[A-Z]{3}") String currency,
        boolean aiGenerated) {
}
