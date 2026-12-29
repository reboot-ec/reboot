package com.reboot.recycling;

import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class Directory {
    RecyclingService.Profile profile(UUID userId) {
        throw new UnsupportedOperationException("RED: Identity profile lookup is not implemented");
    }

    RecyclingService.Membership membership(RecyclingService.Actor actor) {
        throw new UnsupportedOperationException("RED: Organization membership lookup is not implemented");
    }

    boolean activeRecyclingCenter(UUID organizationId) {
        throw new UnsupportedOperationException("RED: Recycling center lookup is not implemented");
    }
}
