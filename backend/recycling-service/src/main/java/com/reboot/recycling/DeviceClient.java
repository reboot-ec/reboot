package com.reboot.recycling;

import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class DeviceClient {
    boolean eligible(UUID deviceId, UUID ownerId) {
        throw new UnsupportedOperationException("RED: Device eligibility lookup is not implemented");
    }

    void registerConsent(RecyclingRequest request, RecyclingService.Actor owner) {
        throw new UnsupportedOperationException("RED: Device consent registration is not implemented");
    }

    void revokeConsent(RecyclingRequest request) {
        throw new UnsupportedOperationException("RED: Device consent revocation is not implemented");
    }

    void reserve(RecyclingRequest request) {
        throw new UnsupportedOperationException("RED: Device reservation is not implemented");
    }

    boolean active(RecyclingRequest request) {
        throw new UnsupportedOperationException("RED: Device reservation lookup is not implemented");
    }

    void release(RecyclingRequest request) {
        throw new UnsupportedOperationException("RED: Device reservation release is not implemented");
    }

    boolean released(RecyclingRequest request) {
        throw new UnsupportedOperationException("RED: Device release proof lookup is not implemented");
    }

    boolean complete(RecyclingRequest request, UUID publicationClosureId, RecyclingService.Actor provider) {
        throw new UnsupportedOperationException("RED: Device recycling completion is not implemented");
    }
}
