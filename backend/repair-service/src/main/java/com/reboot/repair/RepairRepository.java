package com.reboot.repair;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.reboot.repair.RepairCreation.Binding;

@Repository
class RepairRepository {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Outbox outbox;
    private final String subject;
    private final Signals signals;

    RepairRepository(JdbcTemplate db, TransactionTemplate tx, Outbox outbox, Signals signals,
                     @Value("${reservation.subject:}") String subject) {
        this.db = db;
        this.tx = tx;
        this.outbox = outbox;
        this.subject = subject;
        this.signals = signals;
    }

    record Intent(Binding binding, Api.Create input, String outcome) {
        UUID id() { return binding.operationId(); }

        Intent matching(Api.Create command) {
            if (!input.equals(command)) throw new RepairException("IDEMPOTENCY_CONFLICT");
            if ("ABANDONED".equals(outcome)) throw new RepairException("CREATION_ABANDONED");
            return this;
        }
    }

    record Snapshot(Binding binding, UUID shop, String problem, Repair repair,
                    Instant created, Instant updated, Instant quoted) {
        UUID id() { return binding.operationId(); }

        Api.Detail detail() {
            var q = repair.quote();
            return new Api.Detail(id(), binding.deviceId(), shop, problem, repair.status(), repair.version(),
                    q == null ? null : new Api.Quote(q.id(), q.work(), q.amount(), q.currency(), quoted), created, updated);
        }

        Api.Summary summary() {
            return new Api.Summary(id(), binding.deviceId(), shop, repair.status(), repair.version(), created, updated);
        }
    }

    static Binding binding(ResultSet rs) throws SQLException {
        return new Binding(rs.getObject("reservation_id", UUID.class), rs.getObject("device_id", UUID.class),
                rs.getString("purpose"), rs.getObject("repair_id", UUID.class),
                rs.getObject("requester_id", UUID.class), rs.getString("service_subject"));
    }

    private Intent intent(ResultSet rs, int row) throws SQLException {
        Binding b = binding(rs);
        return new Intent(b, new Api.Create(b.deviceId(), rs.getObject("provider_organization_id", UUID.class),
                rs.getString("problem")), rs.getString("outcome"));
    }

    Intent find(UUID owner, UUID key) {
        return db.query("select * from repair_creation_intents where requester_id=? and idempotency_key=?",
                this::intent, owner, key).stream().findFirst().orElse(null);
    }

    record Attempt(Intent intent, boolean fresh) {}

    Attempt begin(UUID owner, UUID key, Api.Create input) {
        if (subject.isBlank()) throw new RepairException("DEPENDENCY_UNAVAILABLE");
        return tx.execute(status -> {
            int inserted = db.update("""
                    insert into repair_creation_intents(repair_id,reservation_id,requester_id,idempotency_key,
                        device_id,provider_organization_id,problem,service_subject)
                    values (?,?,?,?,?,?,?,?) on conflict (requester_id,idempotency_key) do nothing
                    """, UUID.randomUUID(), UUID.randomUUID(), owner, key, input.deviceId(),
                    input.providerOrganizationId(), input.problem(), subject);
            return new Attempt(find(owner, key).matching(input), inserted == 1);
        });
    }

    Intent current(UUID id) {
        return db.queryForObject("select * from repair_creation_intents where repair_id=?", this::intent, id);
    }

    void quarantine(UUID id) {
        db.update("""
                update repair_creation_intents set outcome='ABANDONED',release_pending=true,
                    next_attempt_at=null,last_error_code='RESERVATION_INCONSISTENT'
                where repair_id=? and outcome='PENDING'
                """, id);
    }

    void abandon(UUID id, String reason) {
        db.update("""
                update repair_creation_intents set outcome='ABANDONED', release_pending=true,
                    next_attempt_at=now(), last_error_code=? where repair_id=? and outcome='PENDING'
                """, reason, id);
    }

    boolean finish(Intent original, Repair initial) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            Intent locked = db.queryForObject("select * from repair_creation_intents where repair_id=? for update",
                    this::intent, original.id()).matching(original.input());
            if ("CREATED".equals(locked.outcome())) return false;
            if (!original.binding().equals(locked.binding())) throw new RepairException("RESERVATION_INCONSISTENT");
            OffsetDateTime now = timestamp();
            db.update("""
                    insert into repair_requests(id, device_id, owner_user_id, provider_organization_id,
                        problem,status,created_at,updated_at)
                    select repair_id, device_id, requester_id, provider_organization_id, problem,'REQUESTED',?,?
                    from repair_creation_intents where repair_id=?
                    """, now, now, original.id());
            db.update("update repair_creation_intents set outcome='CREATED' where repair_id=?", original.id());
            append(original.id(), null, initial, locked.binding().requesterId(), false, now);
            return true;
        }));
    }

    private static final String SELECT = """
            select i.*,r.owner_user_id,r.device_id as equipment,r.provider_organization_id as assigned,r.status,r.version,r.created_at as started,r.updated_at,
                q.id as quote_id,q.work,q.amount,q.currency,q.created_at as quoted
            from repair_requests r join repair_creation_intents i on i.repair_id=r.id
            left join repair_quotes q on q.repair_id=r.id
            """;

    private Snapshot snapshot(ResultSet rs, int row) throws SQLException {
        if (!rs.getObject("requester_id").equals(rs.getObject("owner_user_id"))
                || !rs.getObject("device_id").equals(rs.getObject("equipment"))
                || !rs.getObject("provider_organization_id").equals(rs.getObject("assigned"))) {
            signals.event("ownership", "mismatch");
            throw new RepairException("RESERVATION_INCONSISTENT");
        }
        UUID quoteId = rs.getObject("quote_id", UUID.class);
        var quote = quoteId == null ? null : new Repair.Quote(quoteId, rs.getString("work"),
                rs.getBigDecimal("amount").toPlainString(), rs.getString("currency"));
        return new Snapshot(binding(rs), rs.getObject("provider_organization_id", UUID.class),
                rs.getString("problem"), new Repair(Repair.Status.valueOf(rs.getString("status")),
                rs.getLong("version"), quote), rs.getTimestamp("started").toInstant(),
                rs.getTimestamp("updated_at").toInstant(), quote == null ? null : rs.getTimestamp("quoted").toInstant());
    }

    Snapshot get(UUID id) {
        return db.query(SELECT + " where r.id=?", this::snapshot, id).stream().findFirst()
                .orElseThrow(() -> new RepairException("NOT_FOUND"));
    }

    List<Snapshot> list(UUID scope, boolean provider, Repair.Status filter, OffsetDateTime before,
                        UUID last, int limit) {
        String sql = SELECT + (provider ? " where r.provider_organization_id=?" : " where r.owner_user_id=?");
        List<Object> args = new ArrayList<>();
        args.add(scope);
        if (filter != null) {
            sql += " and r.status=?";
            args.add(filter.name());
        }
        if (before != null) {
            sql += " and (r.created_at,r.id)<(?,?)";
            args.add(before);
            args.add(last);
        }
        args.add(limit);
        return db.query(sql + " order by r.created_at desc,r.id desc limit ?", this::snapshot, args.toArray());
    }

    List<Api.History> history(UUID id, long after, long through, int limit) {
        return db.query("""
                select * from repair_status_history where repair_id=? and version>? and version<=?
                order by version limit ?
                """, (rs, n) -> new Api.History(rs.getLong("version"),
                rs.getString("from_status") == null ? null : Repair.Status.valueOf(rs.getString("from_status")),
                Repair.Status.valueOf(rs.getString("to_status")), rs.getString("actor_side"),
                rs.getTimestamp("occurred_at").toInstant()), id, after, through, limit);
    }

    Snapshot update(Snapshot observed, RepairAccess.Actor actor, RepairAccess.Action action, Api.Change command) {
        return tx.execute(status -> {
            var locked = db.queryForObject(SELECT + " where r.id=? for update of r", this::snapshot, observed.id());
            if (!locked.equals(observed)) throw new RepairException("VERSION_CONFLICT");
            new RepairAccess(locked.binding().requesterId(), locked.shop()).require(actor, action);
            Repair old = locked.repair();
            long version = command.version();
            Repair next = switch (action) {
                case QUOTE -> {
                    var offer = (Api.Offer) command;
                    yield old.quote(version, new Repair.Quote(UUID.randomUUID(), offer.work(), offer.amount(), offer.currency()));
                }
                case ACCEPT -> old.accept(version, ((Api.Decision) command).quoteId());
                case REJECT -> old.reject(version, ((Api.Decision) command).quoteId());
                case START -> old.start(version);
                case COMPLETE -> old.complete(version);
                case CONFIRM -> old.confirm(version);
                case CANCEL -> old.cancel(version);
                default -> throw new RepairException("INVALID_TRANSITION");
            };
            UUID id = locked.id();
            OffsetDateTime now = timestamp();
            if (action == RepairAccess.Action.QUOTE) {
                var q = next.quote();
                db.update("""
                        insert into repair_quotes(id,repair_id,author_user_id,work,amount,currency,created_at)
                        values (?,?,?,?,?,?,?)
                        """, q.id(), id, actor.userId(), q.work(), new BigDecimal(q.amount()), q.currency(), now);
            }
            db.update("update repair_requests set status=?,version=?,updated_at=? where id=?",
                    next.status().name(), next.version(), now, id);
            if (next.terminal()) {
                db.update("update repair_creation_intents set release_pending=true,next_attempt_at=now() where repair_id=?", id);
            }
            append(id, old.status(), next, actor.userId(), actor.membership() != null, now);
            return get(id);
        });
    }

    private static OffsetDateTime timestamp() {
        return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    private void append(UUID id, Repair.Status from, Repair next, UUID actor, boolean provider, OffsetDateTime now) {
        db.update("""
                insert into repair_status_history(repair_id,version,from_status,to_status,actor_user_id,actor_side,occurred_at)
                values (?,?,?,?,?,?,?)
                """, id, next.version(), from == null ? null : from.name(), next.status().name(), actor,
                provider ? "PROVIDER" : "REQUESTER", now);
        outbox.append(id, from, next, now);
    }
}
