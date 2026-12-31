package com.reboot.organization;

import io.micrometer.core.instrument.Metrics;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

public final class CategorySignals {
    private CategorySignals() {}

    public static void record(String operation, String outcome, String reason) {
        Metrics.counter("reboot.category.decisions", "service", "organization", "operation", operation,
                "outcome", outcome, "reason", reason).increment();
        LoggerFactory.getLogger(CategorySignals.class).info(
                "service=organization operation={} outcome={} reason={} requestId={}",
                operation, outcome, reason, MDC.get("requestId"));
    }
}
