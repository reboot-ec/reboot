package com.reboot.repair;

import java.util.UUID;

record Repair(Status status, long version, Quote quote) {
    enum Status {
        REQUESTED, QUOTED, ACCEPTED, IN_PROGRESS, COMPLETED, CLOSED, CANCELLED, REJECTED
    }

    record Quote(UUID id, String work, String amount, String currency) {}

    boolean terminal() {
        return status == Status.CLOSED || status == Status.REJECTED || status == Status.CANCELLED;
    }

    private void check(long expected, Status... allowed) {
        if (expected <= 0) throw new RepairException("VALIDATION_FAILED");
        if (version != expected) throw new RepairException("VERSION_CONFLICT");
        if (!java.util.List.of(allowed).contains(status)) throw new RepairException("INVALID_TRANSITION");
    }

    Repair quote(long expected, Quote offer) {
        check(expected, Status.REQUESTED);
        if (quote != null) throw new RepairException("INVALID_TRANSITION");
        if (offer == null || offer.id() == null || !"USD".equals(offer.currency())
                || offer.amount() == null || !offer.amount().matches("[0-9]{1,10}\\.[0-9]{2}")
                || new java.math.BigDecimal(offer.amount()).signum() <= 0) {
            throw new RepairException("VALIDATION_FAILED");
        }
        String amount = new java.math.BigDecimal(offer.amount()).toPlainString();
        return new Repair(Status.QUOTED, version + 1, new Quote(offer.id(), text(offer.work()), amount, "USD"));
    }

    static String text(String value) {
        if (value == null || value.isBlank() || value.indexOf(0) >= 0) throw new RepairException("VALIDATION_FAILED");
        String trimmed = value.strip();
        if (trimmed.codePointCount(0, trimmed.length()) > 1000) throw new RepairException("VALIDATION_FAILED");
        return trimmed;
    }

    Repair accept(long expected, UUID id) {
        return decide(expected, id, Status.ACCEPTED);
    }

    Repair reject(long expected, UUID id) {
        return decide(expected, id, Status.REJECTED);
    }

    private Repair decide(long expected, UUID id, Status next) {
        check(expected, Status.QUOTED);
        if (!quote.id().equals(id)) throw new RepairException("QUOTE_MISMATCH");
        return new Repair(next, version + 1, quote);
    }

    Repair start(long expected) {
        check(expected, Status.ACCEPTED);
        return new Repair(Status.IN_PROGRESS, version + 1, quote);
    }

    Repair complete(long expected) {
        check(expected, Status.IN_PROGRESS);
        return new Repair(Status.COMPLETED, version + 1, quote);
    }

    Repair confirm(long expected) {
        check(expected, Status.COMPLETED);
        return new Repair(Status.CLOSED, version + 1, quote);
    }

    Repair cancel(long expected) {
        check(expected, Status.REQUESTED, Status.QUOTED, Status.ACCEPTED);
        return new Repair(Status.CANCELLED, version + 1, quote);
    }
}
