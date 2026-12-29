package com.reboot.recycling;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class Signals implements MeterBinder {
    private final JdbcTemplate db;

    Signals(JdbcTemplate db) {
        this.db = db;
    }

    static void transition(RecyclingStatus from, RecyclingStatus to) {
        io.micrometer.core.instrument.Metrics.counter("recycling.transitions",
                "from_status", from == null ? "NONE" : from.name(), "to_status", to.name()).increment();
    }

    static void reservation(String outcome) {
        io.micrometer.core.instrument.Metrics.counter("recycling.reservations", "outcome", outcome).increment();
    }

    static void dependencyError(String dependency) {
        io.micrometer.core.instrument.Metrics.counter("recycling.dependency.errors", "dependency", dependency).increment();
    }

    static void countPublished() {
        io.micrometer.core.instrument.Metrics.counter("recycling.outbox.delivery", "outcome", "published").increment();
    }

    static void countOutboxFailure() {
        io.micrometer.core.instrument.Metrics.counter("recycling.outbox.delivery", "outcome", "failure").increment();
    }

    static void recoveryAttempt(int count) {
        io.micrometer.core.instrument.Metrics.counter("recycling.recovery", "outcome", "attempt").increment(count);
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        registry.gauge("recycling.operations.pending", db, jdbc -> jdbc.queryForObject(
                "select count(*) from recycling_operations where phase not in ('DONE','ABORTED')", Long.class));
        registry.gauge("recycling.outbox.pending", db, jdbc -> jdbc.queryForObject(
                "select count(*) from recycling_outbox where processed_at is null and exhausted_at is null", Long.class));
    }
}
