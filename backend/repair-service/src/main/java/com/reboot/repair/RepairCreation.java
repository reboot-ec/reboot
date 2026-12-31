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

    Repair resume(Binding binding) {
        try {
            verify(binding, device.lookup(binding));
            return new Repair(Repair.Status.REQUESTED, 1, null);
        } catch (RepairException failure) {
            if ("NOT_FOUND".equals(failure.getCode())) return create(binding);
            if ("DEPENDENCY_UNAVAILABLE".equals(failure.getCode())) throw new RepairException("CREATION_PENDING");
            throw failure;
        }
    }

    Repair create(Binding pendingIntent) {
        Reservation grant;
        try {
            grant = device.acquire(pendingIntent);
        } catch (RepairException failure) {
            if (!"DEPENDENCY_UNAVAILABLE".equals(failure.getCode())) throw failure;
            try {
                grant = device.lookup(pendingIntent);
            } catch (RepairException lookup) {
                if ("RESERVATION_INCONSISTENT".equals(lookup.getCode())) throw lookup;
                if (!"NOT_FOUND".equals(lookup.getCode())) throw new RepairException("CREATION_PENDING");
                try {
                    grant = device.acquire(pendingIntent);
                } catch (RepairException retry) {
                    if (!"DEPENDENCY_UNAVAILABLE".equals(retry.getCode())) throw retry;
                    try {
                        grant = device.lookup(pendingIntent);
                    } catch (RepairException unresolved) {
                        if ("RESERVATION_INCONSISTENT".equals(unresolved.getCode())) throw unresolved;
                        throw new RepairException("CREATION_PENDING");
                    }
                }
            }
        }
        verify(pendingIntent, grant);
        return new Repair(Repair.Status.REQUESTED, 1, null);
    }

    static void verify(Binding binding, Reservation grant) {
        if (grant == null || !binding.equals(grant.binding()) || !"ACTIVE".equals(grant.state())) {
            throw new RepairException("RESERVATION_INCONSISTENT");
        }
    }
}
