package com.reboot.recycling;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Component
class PublicationClient {
    record Closure(UUID publicationClosureId, Instant closedAt) {}

    void hold(RecyclingRequest request) {
        throw new UnsupportedOperationException("RED: Publication hold is not implemented");
    }

    boolean held(RecyclingRequest request) {
        throw new UnsupportedOperationException("RED: Publication hold lookup is not implemented");
    }

    void release(RecyclingRequest request) {
        throw new UnsupportedOperationException("RED: Publication hold release is not implemented");
    }

    boolean released(RecyclingRequest request) {
        throw new UnsupportedOperationException("RED: Publication release proof lookup is not implemented");
    }

    Optional<Closure> close(RecyclingRequest request) {
        throw new UnsupportedOperationException("RED: Publication closure is not implemented");
    }
}
