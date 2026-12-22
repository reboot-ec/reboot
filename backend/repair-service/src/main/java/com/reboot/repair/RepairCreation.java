package com.reboot.repair;

import java.util.UUID;

record RepairCreation(Reservations device) {
    record Binding(UUID reservationId, UUID deviceId, String purpose, UUID operationId,
                   UUID requesterId, String serviceSubject) {}

    record Reservation(Binding binding, String state) {}

    interface Reservations {
        Reservation acquire(Binding binding);
        Reservation lookup(Binding binding);
    }

    Repair create(Binding pendingIntent) {
        throw new UnsupportedOperationException("Reservation verification pending");
    }
}
