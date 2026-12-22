package com.reboot.repair;

import com.reboot.common.web.ApiErrors;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.net.http.HttpTimeoutException;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Component
class Signals {
    private static final Logger LOG = LoggerFactory.getLogger(Signals.class);
    private final MeterRegistry meters;

    Signals(MeterRegistry meters, JdbcTemplate db) {
        this.meters = meters;
        gauge(db, "outbox.pending", "count(*) from repair_outbox where published_at is null");
        gauge(db, "outbox.exhausted", "count(*) from repair_outbox where exhausted_at is not null");
        gauge(db, "outbox.age.seconds", "coalesce(extract(epoch from now()-min(created_at)),0) from repair_outbox where published_at is null");
        gauge(db, "reservation.pending", "count(*) from repair_creation_intents where outcome='PENDING'");
        gauge(db, "reservation.age.seconds", "coalesce(extract(epoch from now()-min(created_at)),0) from repair_creation_intents where outcome='PENDING'");
        gauge(db, "release.pending", "count(*) from repair_creation_intents where release_pending");
        gauge(db, "release.exhausted", "count(*) from repair_creation_intents where release_pending and next_attempt_at is null");
        gauge(db, "release.age.seconds", """
                coalesce(extract(epoch from now()-min(coalesce(r.updated_at,i.created_at))),0)
                from repair_creation_intents i left join repair_requests r on r.id=i.repair_id where i.release_pending
                """);
    }

    private void gauge(JdbcTemplate db, String name, String sql) {
        meters.gauge("repair." + name, db, source -> source.queryForObject("select " + sql, Double.class));
    }

    void event(String action, String outcome) {
        meters.counter("repair." + action + ".operations", "outcome", outcome).increment();
        var log = "released".equals(outcome) ? LOG.atInfo() : LOG.atWarn();
        log.log("service=repair action={} outcome={} requestId={}", action, outcome, ApiErrors.requestId());
    }

    void transition(String action, String outcome, String code, long start) {
        if ("committed".equals(outcome)
                && org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            recordTransition(action, outcome, code, start);
                        }
                    });
            return;
        }
        recordTransition(action, outcome, code, start);
    }

    private void recordTransition(String action, String outcome, String code, long start) {
        meters.counter("repair.transitions", "action", action, "outcome", outcome).increment();
        LOG.info("service=repair action={} outcome={} code={} durationMs={} requestId={}",
                action, outcome, code, (System.nanoTime()-start)/1_000_000, ApiErrors.requestId());
    }

    <T> T timed(String dependency, String operation, Supplier<T> call) {
        long start = System.nanoTime();
        String outcome = "success";
        try {
            T result = call.get();
            if (result instanceof Dependencies.Reply reply && reply.status() >= 400) {
                outcome = "rejected";
                meters.counter("repair.dependency.errors", "dependency", dependency, "operation", operation,
                        "reason", outcome).increment();
            }
            return result;
        } catch (RuntimeException failure) {
            outcome = "failure";
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException
                        || cause instanceof java.util.concurrent.TimeoutException) outcome = "timeout";
            }
            meters.counter("repair.dependency.errors", "dependency", dependency, "operation", operation,
                    "reason", outcome).increment();
            throw failure;
        } finally {
            meters.timer("repair.dependency.latency", "dependency", dependency, "operation", operation,
                    "outcome", outcome).record(System.nanoTime()-start, TimeUnit.NANOSECONDS);
            if ("device".equals(dependency)) {
                meters.counter("repair.reservations", "operation", operation, "outcome", outcome).increment();
            }
        }
    }
}
