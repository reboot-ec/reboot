package com.reboot.publication.dto;

import com.reboot.publication.model.PublicationStatus;
import com.reboot.publication.model.PublicationType;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record PublicationResponse(
        UUID id,
        UUID deviceId,
        PublicationType publicationType,
        PublicationStatus status,
        String title,
        String description,
        String category,
        String deviceCondition,
        String location,
        BigDecimal price,
        String currency,
        boolean aiGenerated,
        boolean userConfirmed,
        long version,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
