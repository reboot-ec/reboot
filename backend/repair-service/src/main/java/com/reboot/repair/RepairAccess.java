package com.reboot.repair;

import java.util.UUID;

record RepairAccess(UUID requesterId, UUID providerOrganizationId) {
    enum Action { CREATE, READ, QUOTE, ACCEPT, REJECT, START, COMPLETE, CONFIRM, CANCEL }

    // Inputs assume an active account and, for providers, active membership
    // for this user in the selected active repair shop.
    record Actor(UUID userId, String accountCategory, String classificationStatus, Membership membership) {}
    record Membership(UUID organizationId, String role) {}

    void require(Actor actor, Action action) {
        if (!"VERIFIED".equals(actor.classificationStatus())) throw new RepairException("FORBIDDEN");
        boolean providerAction = action == Action.QUOTE || action == Action.START || action == Action.COMPLETE;
        Membership member = actor.membership();
        if ("INDIVIDUAL".equals(actor.accountCategory()) && member == null && !providerAction
                && requesterId.equals(actor.userId())) return;
        if ("ORGANIZATIONAL".equals(actor.accountCategory()) && member != null
                && providerOrganizationId != null && providerOrganizationId.equals(member.organizationId())
                && (providerAction || action == Action.READ)
                && ("OWNER".equals(member.role()) || "ADMIN".equals(member.role())
                    || (action == Action.READ && "MEMBER".equals(member.role())))) return;
        throw new RepairException("FORBIDDEN");
    }
}
