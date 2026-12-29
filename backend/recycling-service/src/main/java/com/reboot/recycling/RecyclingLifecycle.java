package com.reboot.recycling;

public class RecyclingLifecycle {

    private RecyclingLifecycle() {
    }

    public static boolean canTransition(RecyclingStatus current, RecyclingStatus target) {
        return false;
    }
}
