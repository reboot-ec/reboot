package com.reboot.donation;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

import static com.reboot.donation.DonationService.*;
import static com.reboot.donation.DonationService.Error.*;

@Component
@ConditionalOnProperty(name="donation.recovery-enabled",havingValue="true")
class Recovery {
    private final JdbcTemplate db;
    private final DonationService service;
    private final DonationStore store;

    Recovery(JdbcTemplate db, DonationService service, DonationStore store) {
        this.db = db;
        this.service = service;
        this.store = store;
    }

    private record Job(UUID attempt, UUID donation, UUID device, Phase phase, int attempts) {}

    @Scheduled(fixedDelayString="${donation.recovery-poll-ms:1000}")
    void poll() {
        // Conditional phase change fences delayed acceptance. ACTIVE and receipt phases never expire.
        db.update("""
                update donation_operation set phase='RELEASING',last_error_code='OPERATION_PENDING',
                    next_attempt_at=clock_timestamp(),updated_at=clock_timestamp(),attempts=0
                where phase in ('RESERVING','HOLDING') and suspended_at is null
                    and created_at <= now()-interval '5 minutes'
                """);
        var jobs = db.query("""
                with candidate as (
                    select attempt_id from donation_operation
                    where phase in ('RELEASING','CLOSING','TRANSFERRING') and suspended_at is null
                      and next_attempt_at<=now() order by next_attempt_at limit 1 for update skip locked
                )
                update donation_operation o set next_attempt_at=now()+interval '60 seconds'
                from candidate c where o.attempt_id=c.attempt_id returning o.*
                """, (r,i) -> new Job(r.getObject("attempt_id",UUID.class),r.getObject("donation_id",UUID.class),
                r.getObject("device_id",UUID.class),Phase.valueOf(r.getString("phase")),r.getInt("attempts")));
        for (Job job : jobs) {
            try (var ignored = org.slf4j.MDC.putCloseable("requestId",UUID.randomUUID().toString())) {
                run(job);
            }
        }
    }

    private void run(Job job) {
        String failure = "MISSING_PROOF";
        boolean terminal = false;
        Signals.count("recovery","attempt");
        try {
            var op = store.operation(job.device());
            if (op.isEmpty() || !op.get().attempt().attemptId().equals(job.attempt())) return;
            if (job.phase()==Phase.RELEASING) service.release(job.donation());
            else if (service.reconcile(job.donation()).status()!=Donation.Status.COMPLETED) {
                retry(job,failure,false);
                return;
            }
            Signals.count("recovery","confirmed");
            return;
        } catch (Failure rejected) {
            failure = rejected.code.name();
            terminal = rejected.code!=DEPENDENCY_UNAVAILABLE && rejected.code!=OPERATION_PENDING;
        } catch (RuntimeException unexpected) {
            failure = "LOCAL_FAILURE";
        }
        retry(job,failure,terminal);
    }

    private void retry(Job job,String reason,boolean terminal) {
        boolean stop = terminal || job.attempts()>=9;
        int updated = db.update("""
                update donation_operation set attempts=attempts+1,
                  next_attempt_at=now()+make_interval(secs=>least(300,power(2,attempts))),
                  suspended_at=case when ? then now() end,
                  last_error_code=case when phase='RELEASING' then coalesce(last_error_code,?) else ? end
                where attempt_id=? and phase=? and attempts=? and suspended_at is null
                """,stop,reason,reason,job.attempt(),job.phase().name(),job.attempts());
        if (updated==1) {
            Signals.count("recovery",stop ? "suspended" : "retry");
            if (stop) Signals.alert("recovery",reason);
        }
    }
}
