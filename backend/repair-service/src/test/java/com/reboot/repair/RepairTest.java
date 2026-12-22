package com.reboot.repair;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.UUID;

import static com.reboot.repair.Repair.*;
import static com.reboot.repair.Repair.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class RepairTest {
    private final Quote quote = new Quote(UUID.randomUUID(), "Replace cable", "45.00", "USD");
    private final Repair requested = new Repair(REQUESTED, 1, null);
    private final Repair quoted = new Repair(QUOTED, 2, quote);

    @Test
    @DisplayName("T06 - confirmation closes the completed repair with the original quote")
    void lifecycle() {
        Repair offered = requested.quote(1, quote);
        assertEquals(quoted, offered);
        Repair accepted = offered.accept(2, quote.id());
        assertEquals(new Repair(ACCEPTED, 3, quote), accepted);
        Repair started = accepted.start(3);
        assertEquals(new Repair(IN_PROGRESS, 4, quote), started);
        Repair completed = started.complete(4);
        assertEquals(new Repair(COMPLETED, 5, quote), completed);
        assertEquals(new Repair(CLOSED, 6, quote), completed.confirm(5));
    }

    @Test
    @DisplayName("T06 - rejection binds the original quote")
    void rejection() {
        assertEquals(new Repair(REJECTED, 3, quote), quoted.reject(2, quote.id()));
    }

    @ParameterizedTest(name = "T06 - cancel from {0}")
    @CsvSource({"REQUESTED,1", "QUOTED,2", "ACCEPTED,3"})
    void cancellation(Status status, long version) {
        Quote existing = status == REQUESTED ? null : quote;
        assertEquals(new Repair(CANCELLED, version + 1, existing),
                new Repair(status, version, existing).cancel(version));
    }

    @ParameterizedTest(name = "T07 - cannot cancel from {0}")
    @CsvSource({"IN_PROGRESS,4", "COMPLETED,5", "CLOSED,6", "REJECTED,3", "CANCELLED,3"})
    void invalidCancellation(Status status, long version) {
        Repair repair = new Repair(status, version, quote);
        assertEquals("INVALID_TRANSITION", assertThrows(RepairException.class,
                () -> repair.cancel(version)).getCode());
    }

    @Test
    @DisplayName("T07 - a second quote cannot replace the first")
    void immutableQuote() {
        Quote replacement = new Quote(UUID.randomUUID(), "Replace screen", "99.00", "USD");
        assertEquals("INVALID_TRANSITION", assertThrows(RepairException.class,
                () -> quoted.quote(2, replacement)).getCode());
        assertEquals(new Repair(QUOTED, 2, quote), quoted);
    }

    @Test
    @DisplayName("T07 - acceptance requires the stored quote ID")
    void mismatchedQuote() {
        assertEquals("QUOTE_MISMATCH", assertThrows(RepairException.class,
                () -> quoted.accept(2, UUID.randomUUID())).getCode());
    }

    @ParameterizedTest(name = "T07 - reject invalid quote {index}")
    @CsvSource({"'   ',45.00,USD", "Cable,0.00,USD", "Cable,-1.00,USD", "Cable,10000000000.00,USD",
            "Cable,1.001,USD", "Cable,1.0,USD", "Cable,1.00,EUR"})
    void invalidQuote(String work, String amount, String currency) {
        assertEquals("VALIDATION_FAILED", assertThrows(RepairException.class,
                () -> requested.quote(1, new Quote(UUID.randomUUID(), work, amount, currency))).getCode());
    }

    @Test
    @DisplayName("T05 - stale version fails even for a valid action")
    void staleVersion() {
        assertEquals("VERSION_CONFLICT", assertThrows(RepairException.class,
                () -> quoted.accept(1, quote.id())).getCode());
        assertEquals(new Repair(QUOTED, 2, quote), quoted);
    }
}
