package com.reboot.recycling;

import java.util.UUID;

record RecyclingCommand(UUID id, UUID actorId, String actorScope, UUID idempotencyKey,
                        String commandType, String requestFingerprint, UUID recyclingId,
                        Status status, Integer responseStatus, String responsePayload) {
    enum Status { PENDING, SUCCEEDED, FAILED }
}
