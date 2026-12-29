package com.reboot.recycling;

import org.springframework.stereotype.Component;

@Component
class RecyclingSecurity {
    void authorize(RecyclingService.Actor actor, RecyclingService.Profile profile,
                   RecyclingService.Membership membership, boolean write) {
        throw new UnsupportedOperationException("RED: recycling actor authorization is not implemented");
    }
}
