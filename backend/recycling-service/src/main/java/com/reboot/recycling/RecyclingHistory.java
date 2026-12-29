package com.reboot.recycling;

import java.time.OffsetDateTime;
import java.util.UUID;

record RecyclingHistory(UUID id, UUID recyclingId, long version, RecyclingStatus fromStatus,
                        RecyclingStatus toStatus, ActorSide actorSide, OffsetDateTime occurredAt) {
    enum ActorSide { REQUESTER, PROVIDER }
}
