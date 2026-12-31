package com.reboot.recycling;

import java.time.OffsetDateTime;
import java.time.Instant;
import java.util.UUID;

record RecyclingRequest(UUID id, UUID deviceId, UUID ownerId, UUID providerOrganizationId,
                        UUID publicationId, Long listingVersion, Instant consentAt,
                        long ownershipRevision, UUID consentId, UUID reservationId, UUID coordinationId,
                        UUID completionId, RecyclingStatus status, long version, String notes,
                        OffsetDateTime createdAt, OffsetDateTime updatedAt) {
    RecyclingRequest(UUID id, UUID deviceId, UUID ownerId, UUID providerOrganizationId,
                     long ownershipRevision, UUID consentId, UUID reservationId, UUID coordinationId,
                     UUID completionId, RecyclingStatus status, long version, String notes,
                     OffsetDateTime createdAt, OffsetDateTime updatedAt) {
        this(id, deviceId, ownerId, providerOrganizationId, null, null, null, ownershipRevision,
                consentId, reservationId, coordinationId, completionId, status, version, notes,
                createdAt, updatedAt);
    }
}
