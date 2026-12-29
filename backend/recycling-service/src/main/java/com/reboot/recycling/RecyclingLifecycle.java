package com.reboot.recycling;

import java.util.Map;
import java.util.Set;

public class RecyclingLifecycle {

    private static final Map<RecyclingStatus, Set<RecyclingStatus>> TRANSITIONS = Map.of(
            RecyclingStatus.REQUESTED, Set.of(RecyclingStatus.ACCEPTED, RecyclingStatus.REJECTED, RecyclingStatus.CANCELLED),
            RecyclingStatus.ACCEPTED, Set.of(RecyclingStatus.RECEIVED, RecyclingStatus.CANCELLED),
            RecyclingStatus.RECEIVED, Set.of(RecyclingStatus.PROCESSING),
            RecyclingStatus.PROCESSING, Set.of(RecyclingStatus.COMPLETED),
            RecyclingStatus.REJECTED, Set.of(),
            RecyclingStatus.COMPLETED, Set.of(),
            RecyclingStatus.CANCELLED, Set.of());

    private RecyclingLifecycle() {
    }

    public static boolean canTransition(RecyclingStatus current, RecyclingStatus target) {
        return current != null && target != null && TRANSITIONS.get(current).contains(target);
    }

    public static void requireTransition(RecyclingStatus current, RecyclingStatus target) {
        if (!canTransition(current, target)) {
            throw new IllegalArgumentException("Invalid recycling transition: " + current + " -> " + target);
        }
    }
}
