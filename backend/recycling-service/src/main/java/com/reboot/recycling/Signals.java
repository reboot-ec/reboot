package com.reboot.recycling;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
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
        throw new UnsupportedOperationException("RED: recycling transition metrics are not implemented");
    }

    static void reservation(String outcome) {
        throw new UnsupportedOperationException("RED: recycling reservation metrics are not implemented");
    }

    static void dependencyError(String dependency) {
        throw new UnsupportedOperationException("RED: recycling dependency metrics are not implemented");
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        throw new UnsupportedOperationException("RED: recycling gauges are not implemented");
    }
}
