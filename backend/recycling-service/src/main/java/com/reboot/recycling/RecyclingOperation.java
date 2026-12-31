package com.reboot.recycling;

import java.time.OffsetDateTime;
import java.util.UUID;

record RecyclingOperation(UUID id, UUID commandId, UUID recyclingId, UUID deviceId, UUID ownerId,
                          UUID providerOrganizationId, long ownershipRevision, UUID consentId,
                          UUID reservationId, UUID publicationCoordinationId, UUID completionId,
                          Type operationType, String phase, String confirmedEvidence, int attempts,
                          OffsetDateTime nextAttemptAt, OffsetDateTime exhaustedAt) {
    enum Type { CREATE, ACCEPT, CANCEL, COMPLETE }
}
