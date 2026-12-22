package com.reboot.repair;

import java.util.UUID;

record RepairAccess(UUID requesterId, UUID providerOrganizationId) {
    enum Action { CREATE, READ, QUOTE, ACCEPT, START, COMPLETE, CANCEL }

    // Inputs assume an active account and, for providers, active membership
    // for this user in the selected active repair shop.
    record Actor(UUID userId, String accountCategory, String classificationStatus, Membership membership) {}
    record Membership(UUID organizationId, String role) {}

    void require(Actor actor, Action action) {
        throw new UnsupportedOperationException("Authorization pending");
    }
}
