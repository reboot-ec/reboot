package com.reboot.repair;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.UUID;

import static com.reboot.repair.RepairAccess.*;
import static com.reboot.repair.RepairAccess.Action.*;
import static org.junit.jupiter.api.Assertions.*;

class RepairAccessTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID shop = UUID.randomUUID();
    private final RepairAccess access = new RepairAccess(owner, shop);
    private final Actor requester = new Actor(owner, "INDIVIDUAL", "VERIFIED", null);

    @ParameterizedTest
    @EnumSource(Action.class)
    void contradictoryEvidenceNeverGrantsScopeT15(Action action) {
        denied(new Actor(owner,"INDIVIDUAL","VERIFIED",new Membership(shop,"OWNER")),action);
        denied(new Actor(owner,"ORGANIZATIONAL","VERIFIED",null),action);
        denied(new Actor(owner,"ORGANIZATIONAL","PENDING",new Membership(shop,"ADMIN")),action);
        denied(new Actor(owner,"ORGANIZATIONAL","CONFLICT",new Membership(shop,"ADMIN")),action);
    }

    @ParameterizedTest(name = "T02 - personal owner may {0}")
    @EnumSource(value = Action.class, names = {"CREATE", "READ", "ACCEPT", "CANCEL"})
    void personalOwner(Action action) {
        assertDoesNotThrow(() -> access.require(requester, action));
    }

    @Test
    @DisplayName("T02 - another individual cannot accept")
    void wrongOwner() {
        denied(new Actor(UUID.randomUUID(), "INDIVIDUAL", "VERIFIED", null), ACCEPT);
    }

    @ParameterizedTest(name = "T15 - {0} with classification {1} cannot create personally")
    @CsvSource({"ORGANIZATIONAL,VERIFIED", "INDIVIDUAL,PENDING", "INDIVIDUAL,CONFLICT"})
    void invalidPersonalScope(String category, String classification) {
        denied(new Actor(owner, category, classification, null), CREATE);
    }

    @ParameterizedTest(name = "T03 - assigned {0} may {1}")
    @CsvSource({"OWNER,QUOTE", "ADMIN,QUOTE", "OWNER,START", "ADMIN,START",
            "OWNER,COMPLETE", "ADMIN,COMPLETE", "MEMBER,READ"})
    void assignedShop(String role, Action action) {
        assertDoesNotThrow(() -> access.require(provider(shop, role), action));
    }

    @ParameterizedTest(name = "T03 - MEMBER cannot {0}")
    @EnumSource(value = Action.class, names = {"QUOTE", "START", "COMPLETE"})
    void memberReadOnly(Action action) {
        denied(provider(shop, "MEMBER"), action);
    }

    @Test
    @DisplayName("T03 - administrator of another shop cannot quote")
    void wrongShop() {
        denied(provider(UUID.randomUUID(), "ADMIN"), QUOTE);
    }

    @ParameterizedTest(name = "T02/T03 - shop owner cannot {0}")
    @EnumSource(value = Action.class, names = {"CREATE", "ACCEPT"})
    void providerCannotRepresentRequester(Action action) {
        denied(provider(shop, "OWNER"), action);
    }

    @Test
    @DisplayName("T03 - requester cannot complete work")
    void wrongSide() {
        denied(requester, COMPLETE);
    }

    private Actor provider(UUID organizationId, String role) {
        return new Actor(UUID.randomUUID(), "ORGANIZATIONAL", "VERIFIED",
                new Membership(organizationId, role));
    }

    private void denied(Actor actor, Action action) {
        assertEquals("FORBIDDEN", assertThrows(RepairException.class,
                () -> access.require(actor, action)).getCode());
    }
}
