package com.reboot.repair;

import java.util.UUID;

record Repair(Status status, long version, Quote quote) {
    enum Status {
        REQUESTED, QUOTED, ACCEPTED, IN_PROGRESS, COMPLETED, CLOSED, CANCELLED, REJECTED
    }

    record Quote(UUID id, String work, String amount, String currency) {}

    Repair quote(long expectedVersion, Quote offer) {
        throw new UnsupportedOperationException("Quotation pending");
    }

    Repair accept(long expectedVersion, UUID quoteId) {
        throw new UnsupportedOperationException("Acceptance pending");
    }

    Repair reject(long expectedVersion, UUID quoteId) {
        throw new UnsupportedOperationException("Rejection pending");
    }

    Repair start(long expectedVersion) {
        throw new UnsupportedOperationException("Start pending");
    }

    Repair complete(long expectedVersion) {
        throw new UnsupportedOperationException("Completion pending");
    }

    Repair confirm(long expectedVersion) {
        throw new UnsupportedOperationException("Confirmation pending");
    }

    Repair cancel(long expectedVersion) {
        throw new UnsupportedOperationException("Cancellation pending");
    }
}
