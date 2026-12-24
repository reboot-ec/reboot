package com.reboot.donation;

import com.reboot.common.web.ApiErrors;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Component
class Signals implements MeterBinder {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(Signals.class);
    private final JdbcTemplate db;

    Signals(JdbcTemplate db) { this.db = db; }

    static void count(String name,String outcome) {
        Metrics.counter("donation."+name,"outcome",outcome).increment();
    }

    static void alert(String action,String code) {
        count(action+".alerts","review");
        LOG.error("service=donation action={} outcome=review code={} requestId={}",action,code,ApiErrors.requestId());
    }

    static void committed(DonationService.Event event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                Metrics.counter("donation.transitions","action",event.to().name(),"outcome","committed").increment();
                LOG.info("service=donation action={} outcome=committed requestId={}",event.to(),ApiErrors.requestId());
            }
        });
    }

    void event(String provider,String outcome) {
        Metrics.counter("donation.dependency.errors","provider",provider,"outcome",outcome).increment();
    }

    Dependencies.Reply timed(String provider,String operation,Supplier<Dependencies.Reply> request) {
        long started = System.nanoTime();
        String outcome = "failure";
        try {
            var reply = request.get();
            outcome = reply.status()>=400 ? "rejected" : "success";
            return reply;
        } catch (RuntimeException failure) {
            if (failure.getCause() instanceof java.util.concurrent.TimeoutException
                    || failure.getCause() instanceof java.net.http.HttpTimeoutException) outcome = "timeout";
            event(provider,outcome);
            throw failure;
        } finally {
            long elapsed = System.nanoTime()-started;
            Metrics.timer("donation.dependency","provider",provider,"operation",operation,"outcome",outcome)
                    .record(elapsed,TimeUnit.NANOSECONDS);
            String name = switch(operation.split("_")[0]) {
                case "reserve" -> "reservations";
                case "hold" -> "holds";
                case "close" -> "closure";
                case "transfer" -> "transfers";
                default -> null;
            };
            if (name!=null) Metrics.counter("donation."+name,"operation",operation,"outcome",outcome).increment();
            LOG.info("service=donation action={} outcome={} durationMs={} requestId={}",operation,outcome,
                    TimeUnit.NANOSECONDS.toMillis(elapsed),ApiErrors.requestId());
        }
    }

    @Override public void bindTo(MeterRegistry registry) {
        registry.gauge("donation.outbox.pending",db,j -> j.queryForObject(
                "select count(*) from donation_outbox where published_at is null",Long.class));
        registry.gauge("donation.outbox.exhausted",db,j -> j.queryForObject(
                "select count(*) from donation_outbox where exhausted_at is not null",Long.class));
        registry.gauge("donation.outbox.oldest.seconds",db,j -> j.queryForObject("""
                select coalesce(extract(epoch from now()-min(occurred_at)),0)
                from donation_outbox where published_at is null
                """,Double.class));
        registry.gauge("donation.operations.suspended",db,j -> j.queryForObject(
                "select count(*) from donation_operation where suspended_at is not null",Long.class));
        for (String phase : java.util.List.of("RESERVING","HOLDING","RELEASING","CLOSING","TRANSFERRING")) {
            var tags = io.micrometer.core.instrument.Tags.of("phase",phase);
            registry.gauge("donation.operations.pending",tags,db,j -> j.queryForObject(
                    "select count(*) from donation_operation where phase=?",Long.class,phase));
            registry.gauge("donation.operations.oldest.seconds",tags,db,j -> j.queryForObject(
                    "select coalesce(extract(epoch from now()-min(updated_at)),0) from donation_operation where phase=?",
                    Double.class,phase));
        }
    }
}
