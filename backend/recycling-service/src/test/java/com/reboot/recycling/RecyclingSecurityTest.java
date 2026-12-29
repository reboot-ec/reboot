package com.reboot.recycling;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RecyclingSecurityTest {
    private final RecyclingSecurity security = new RecyclingSecurity();
    private final UUID userId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final RecyclingService.Actor personal = new RecyclingService.Actor(userId, null);
    private final RecyclingService.Actor provider = new RecyclingService.Actor(userId, organizationId);

    @Test
    void rejectsInactiveOrUnverifiedAccounts() {
        assertDenied(personal, new RecyclingService.Profile("SUSPENDED", "VERIFIED", "INDIVIDUAL"), null, false);
        assertDenied(personal, new RecyclingService.Profile("ACTIVE", "PENDING", "INDIVIDUAL"), null, false);
    }

    @Test
    void providerMemberCanReadButCannotWrite() {
        var profile = new RecyclingService.Profile("ACTIVE", "VERIFIED", "ORGANIZATIONAL");
        var member = new RecyclingService.Membership("RECYCLING_CENTER", "ACTIVE", "ACTIVE", "MEMBER");
        assertDoesNotThrow(() -> security.authorize(provider, profile, member, false));
        assertDenied(provider, profile, member, true);
    }

    @Test
    void providerOwnerAndAdminCanWrite() {
        var profile = new RecyclingService.Profile("ACTIVE", "VERIFIED", "ORGANIZATIONAL");
        for (String role : java.util.List.of("OWNER", "ADMIN")) {
            var membership = new RecyclingService.Membership("RECYCLING_CENTER", "ACTIVE", "ACTIVE", role);
            assertDoesNotThrow(() -> security.authorize(provider, profile, membership, true));
        }
    }

    @Test
    void keepsPersonalAndRecyclingCenterScopesSeparate() {
        assertDenied(new RecyclingService.Actor(userId, organizationId),
                new RecyclingService.Profile("ACTIVE", "VERIFIED", "INDIVIDUAL"),
                new RecyclingService.Membership("RECYCLING_CENTER", "ACTIVE", "ACTIVE", "OWNER"), true);
        assertDenied(personal, new RecyclingService.Profile("ACTIVE", "VERIFIED", "ORGANIZATIONAL"), null, true);
        assertDenied(provider, new RecyclingService.Profile("ACTIVE", "VERIFIED", "ORGANIZATIONAL"),
                new RecyclingService.Membership("SCHOOL", "ACTIVE", "ACTIVE", "OWNER"), true);
    }

    private void assertDenied(RecyclingService.Actor actor, RecyclingService.Profile profile,
                              RecyclingService.Membership membership, boolean write) {
        RecyclingService.Failure failure = assertThrows(RecyclingService.Failure.class,
                () -> security.authorize(actor, profile, membership, write));
        assertEquals(403, failure.status());
    }
}
