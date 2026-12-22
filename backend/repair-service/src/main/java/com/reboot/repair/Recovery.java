package com.reboot.repair;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import static com.reboot.repair.RepairCreation.*;

@Component
class Recovery {
    private final JdbcTemplate db;
    private final DeviceClient device;
    private final Signals signals;
    private final int expiry;
    private final int attempts;

    Recovery(JdbcTemplate db, DeviceClient device, Signals signals,
             @Value("${repair.pending-seconds:300}") int expiry,
             @Value("${repair.release.attempts:10}") int attempts) {
        this.db = db;
        this.device = device;
        this.signals = signals;
        this.expiry = expiry;
        this.attempts = attempts;
    }

    static int delay(int failures) {
        return Math.min(300, 1 << Math.min(failures, 9));
    }

    private record Claim(Binding binding, int attempt) {}

    void run() {
        int count = db.update("""
                update repair_creation_intents set outcome='ABANDONED',release_pending=true,next_attempt_at=now()
                where repair_id in (select repair_id from repair_creation_intents
                    where outcome='PENDING' and created_at<=now()-? * interval '1 second'
                    order by created_at limit 50 for update skip locked) and outcome='PENDING'
                """, expiry);
        if (count > 0) signals.event("reservation", "abandoned");
        for (int i = 0; i < 10; i++) {
            // Short claim lease fences responses without holding a database lock during I/O.
            var rows = db.query("""
                    update repair_creation_intents set next_attempt_at=now()+interval '60 seconds', attempts=attempts+1
                    where repair_id=(select i.repair_id from repair_creation_intents i
                        where release_pending and next_attempt_at<=now() and (outcome='ABANDONED' or
                            exists (select 1 from repair_requests r where r.id=i.repair_id
                                and r.status in ('CLOSED','REJECTED','CANCELLED')))
                        order by next_attempt_at limit 1 for update of i skip locked)
                    returning *
                    """, (rs,n) -> new Claim(RepairRepository.binding(rs), rs.getInt("attempts")));
            if (rows.isEmpty()) return;
            clean(rows.get(0));
        }
    }

    private void clean(Claim claim) {
        Binding b = claim.binding();
        try {
            Reservation response;
            try {
                response = device.release(b);
            } catch (RepairException failure) {
                if (!"DEPENDENCY_UNAVAILABLE".equals(failure.getCode())) throw failure;
                response = device.lookup(b);
            }
            if (!b.equals(response.binding())) throw new RepairException("RESERVATION_INCONSISTENT");
            if (!"RELEASED".equals(response.state()) && !"CANCELLED".equals(response.state())) {
                throw new RepairException("DEPENDENCY_UNAVAILABLE");
            }
            db.update("""
                    update repair_creation_intents set release_pending=false,closed_at=now(),next_attempt_at=null,
                        last_error_code=null where repair_id=? and release_pending and attempts=?
                    """, b.operationId(), claim.attempt());
            signals.event("reservation", "released");
        } catch (RepairException failure) {
            boolean stop = claim.attempt() >= attempts || switch (failure.getCode()) {
                case "NOT_FOUND", "DEPENDENCY_UNAVAILABLE" -> false;
                default -> true;
            };
            db.update("""
                    update repair_creation_intents set last_error_code=?,
                        next_attempt_at=case when ? then null else now()+? * interval '1 second' end
                    where repair_id=? and release_pending and attempts=?
                    """, failure.getCode(), stop, delay(claim.attempt()-1), b.operationId(), claim.attempt());
            signals.event("reservation", stop ? "exhausted" : "retry");
        }
    }
}
