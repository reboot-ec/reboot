package com.reboot.device.model;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeviceReservationConsentTest {
    @Test
    void donationConsentRuleDoesNotAcceptRecyclingRows() throws Exception {
        DeviceReservation reservation = row("RECYCLING", "ACTIVE", Instant.now());
        assertThatThrownBy(reservation::requireConsent)
                .hasMessage("Active donation consent required.");
        reservation.requireRecyclingConsent();
    }

    @Test
    void cancelledRecyclingConsentCannotBeUsedForCompletion() throws Exception {
        DeviceReservation reservation = row("RECYCLING", "ACTIVE", Instant.now());
        reservation.cancelRecyclingConsent();
        assertThatThrownBy(reservation::requireRecyclingConsent)
                .hasMessage("Active recycling consent required.");
    }

    private static DeviceReservation row(String purpose, String state, Instant consent) throws Exception {
        DeviceReservation row = new DeviceReservation();
        set(row, "reservationId", UUID.randomUUID());
        set(row, "deviceId", UUID.randomUUID());
        set(row, "purpose", purpose);
        set(row, "operationId", UUID.randomUUID());
        set(row, "requesterId", UUID.randomUUID());
        set(row, "serviceSubject", "recycling-service");
        set(row, "state", state);
        set(row, "consentAt", consent);
        return row;
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = DeviceReservation.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
