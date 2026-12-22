package com.reboot.repair;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InOrder;

import java.util.UUID;

import static com.reboot.repair.RepairCreation.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepairCreationTest {
    private final Reservations device = mock(Reservations.class);
    private final RepairCreation creation = new RepairCreation(device);
    private final Binding binding = new Binding(UUID.randomUUID(), UUID.randomUUID(), "REPAIR",
            UUID.randomUUID(), UUID.randomUUID(), "repair-service");

    @Test
    @DisplayName("T06/T10 - creation requires an ACTIVE Device grant for the exact intent")
    void activeReservation() {
        when(device.acquire(binding)).thenReturn(new Reservation(binding, "ACTIVE"));
        Repair result = creation.create(binding);
        verify(device).acquire(binding);
        assertEquals(new Repair(Repair.Status.REQUESTED, 1, null), result);
    }

    @Test
    @DisplayName("T18 - a grant for a different requester cannot authorize creation")
    void inconsistentBinding() {
        Binding other = new Binding(binding.reservationId(), binding.deviceId(), binding.purpose(),
                binding.operationId(), UUID.randomUUID(), binding.serviceSubject());
        when(device.acquire(binding)).thenReturn(new Reservation(other, "ACTIVE"));
        assertEquals("RESERVATION_INCONSISTENT", assertThrows(RepairException.class,
                () -> creation.create(binding)).getCode());
    }

    @Test
    @DisplayName("T10 - a closed reservation cannot authorize creation")
    void inactiveGrant() {
        when(device.acquire(binding)).thenReturn(new Reservation(binding, "RELEASED"));
        assertThrows(RepairException.class, () -> creation.create(binding));
    }

    @ParameterizedTest(name = "T10 - definitive Device conflict {0} stops acquisition")
    @CsvSource({"DEVICE_RESERVED", "DEVICE_ARCHIVED", "RESERVATION_CLOSED"})
    void conflict(String code) {
        when(device.acquire(binding)).thenThrow(new RepairException(code));
        assertEquals(code, assertThrows(RepairException.class, () -> creation.create(binding)).getCode());
        verify(device).acquire(binding);
        verifyNoMoreInteractions(device);
    }

    @Test
    @DisplayName("T18 - unavailable PUT and verification GET leave creation pending")
    void unavailable() {
        when(device.acquire(binding)).thenThrow(new RepairException("DEPENDENCY_UNAVAILABLE"));
        when(device.lookup(binding)).thenThrow(new RepairException("DEPENDENCY_UNAVAILABLE"));
        assertEquals("CREATION_PENDING", assertThrows(RepairException.class,
                () -> creation.create(binding)).getCode());
        InOrder calls = inOrder(device);
        calls.verify(device).acquire(binding);
        calls.verify(device).lookup(binding);
    }
}
