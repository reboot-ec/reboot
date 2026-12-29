package com.reboot.recycling;

import java.time.OffsetDateTime;
import java.util.UUID;

record RecyclingRequest(UUID id, UUID deviceId, UUID ownerId, UUID providerOrganizationId,
                        long ownershipRevision, UUID consentId, UUID reservationId, UUID coordinationId,
                        UUID completionId, RecyclingStatus status, long version, String notes,
                        OffsetDateTime createdAt, OffsetDateTime updatedAt) {
}
