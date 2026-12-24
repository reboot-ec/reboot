package com.reboot.donation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reboot.common.events.EventMetadata;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.reboot.donation.Donation.*;
import static com.reboot.donation.DonationService.*;
import static com.reboot.donation.DonationService.Error.*;
import com.reboot.donation.DonationService.Error;

@Component
class DonationStore implements Repository, Outbox {
    static final String TOPIC = "donation.status-changed.v1";
    private static final String LIVE = " phase not in ('DONE','ABORTED') ";
    private final JdbcTemplate db;
    private final ObjectMapper json;

    DonationStore(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID id(ResultSet r, String name) throws SQLException {
        return r.getObject(name, UUID.class);
    }

    static Donation row(ResultSet r, int index) throws SQLException {
        Listing listing = new Listing(id(r,"publication_id"), id(r,"device_id"), id(r,"donor_id"),
                r.getLong("listing_version"), r.getLong("ownership_revision"));
        return new Donation(id(r,"id"), listing, id(r,"recipient_organization_id"), id(r,"requester_id"),
                r.getString("purpose"), Status.valueOf(r.getString("status")), r.getLong("version"));
    }

    public Donation find(UUID id) {
        return db.query("select * from donation where id=?", DonationStore::row, id).stream()
                .findFirst().orElseThrow(() -> new Failure(NOT_FOUND));
    }

    public void lock(UUID device) {
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))", rs -> { }, device.toString());
        db.query("select id from donation where device_id=? order by id for update", rs -> { }, device);
    }

    public List<Donation> otherRequests(UUID device, UUID selected) {
        return db.query("select * from donation where device_id=? and id<>? and status='REQUESTED' order by id",
                DonationStore::row, device, selected);
    }

    public Optional<UUID> latest(UUID device) {
        return db.queryForList("""
                select attempt_id from donation_operation where device_id=? order by created_at desc,attempt_id desc limit 1
                """, UUID.class, device).stream().findFirst();
    }

    public void save(Donation d) {
        Listing l = d.listing();
        if (d.version() == 1) {
            db.update("""
                    insert into donation(id,device_id,publication_id,listing_version,ownership_revision,donor_id,
                        recipient_organization_id,requester_id,purpose,status,version)
                    values(?,?,?,?,?,?,?,?,?,?,1)
                    """, d.id(), l.deviceId(), l.publicationId(), l.listingVersion(), l.ownershipRevision(), l.donorId(),
                    d.recipientId(), d.requesterId(), d.purpose(), d.status().name());
        } else if (db.update("""
                update donation set status=?,version=version+1,updated_at=clock_timestamp()
                where id=? and version=?
                """, d.status().name(), d.id(), d.version()-1) != 1) throw new Failure(VERSION_CONFLICT);
    }

    public void history(Event e, UUID actor) {
        db.update("""
                insert into donation_history(donation_id,version,from_status,to_status,actor_kind,actor_id,reason_code,occurred_at)
                values(?,?,?,?,?,?,?,clock_timestamp())
                """, e.donationId(), e.version(), e.from()==null ? null : e.from().name(), e.to().name(),
                actor == null ? "SYSTEM" : "USER", actor, e.reason());
    }

    public void append(Event e) {
        OffsetDateTime at = db.queryForObject("select occurred_at from donation_history where donation_id=? and version=?",
                OffsetDateTime.class, e.donationId(), e.version());
        var payload = json.createObjectNode();
        EventMetadata.write(payload, e.eventId(), TOPIC, at.withOffsetSameInstant(ZoneOffset.UTC));
        payload.putObject("data").put("donationId", e.donationId().toString()).put("version", e.version())
                .put("fromStatus", e.from()==null ? null : e.from().name()).put("toStatus", e.to().name());
        db.update("""
                insert into donation_outbox(event_id,donation_id,version,event_type,payload,occurred_at)
                values(?,?,?,?,cast(? as jsonb),?)
                """, e.eventId(), e.donationId(), e.version(), TOPIC, payload.toString(), at);
    }

    private static String scope(Actor actor) {
        return actor.organizationId() == null ? "PERSONAL" : actor.organizationId().toString();
    }

    private static String hash(Command c, Request request) {
        String input = request == null ? c.action()+"|"+c.donationId()+"|"+c.expectedVersion()
                : "CREATE|"+request.publicationId()+"|"+request.purpose();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public void start(Command c, Request request) {
        if (c.action() != Action.CREATE && find(c.donationId()).version() != c.expectedVersion())
            throw new Failure(VERSION_CONFLICT);
        int rows = db.update("""
                insert into donation_command(id,actor_id,scope,command_key,donation_id,action,expected_version,
                    request_hash,outcome) values(?,?,?,?,?,?,?,?,'PENDING') on conflict do nothing
                """, UUID.randomUUID(), c.actor().userId(), scope(c.actor()), c.key(), c.donationId(),
                c.action().name(), c.expectedVersion(), hash(c,request));
        if (rows != 1) throw new Failure(OPERATION_PENDING);
    }

    private record Stored(Command command, String hash, String outcome, String error, long version, String status) {}

    private Optional<Stored> stored(Actor actor, UUID key) {
        return db.query("""
                select c.*,h.to_status from donation_command c left join donation_history h
                  on h.donation_id=c.donation_id and h.version=c.result_version
                where c.actor_id=? and c.scope=? and c.command_key=?
                """, (r,i) -> new Stored(new Command(key,actor,id(r,"donation_id"),Action.valueOf(r.getString("action")),
                r.getLong("expected_version")),r.getString("request_hash"),r.getString("outcome"),r.getString("error_code"),
                r.getLong("result_version"),r.getString("to_status")),actor.userId(),scope(actor),key).stream().findFirst();
    }

    private Donation original(Stored stored) {
        Donation d = find(stored.command().donationId());
        return new Donation(d.id(),d.listing(),d.recipientId(),d.requesterId(),d.purpose(),
                Status.valueOf(stored.status()),stored.version());
    }

    public Optional<Donation> creation(Actor actor, UUID key, Request request) {
        return stored(actor,key).map(s -> {
            if (s.command().action()!=Action.CREATE || !s.hash().equals(hash(s.command(),request)))
                throw new Failure(KEY_REUSED);
            return original(s);
        });
    }

    public Optional<Receipt> receipt(Actor actor, UUID key) {
        return stored(actor,key).map(s -> {
            if (s.command().action()==Action.CREATE) throw new Failure(KEY_REUSED);
            return new Receipt(s.command(), "COMMITTED".equals(s.outcome()) ? original(s) : null,
                    "ABORTED".equals(s.outcome()) ? Error.valueOf(s.error()) : null);
        });
    }

    public void finish(Receipt receipt) {
        Command c = receipt.command();
        one(db.update("""
                update donation_command set outcome='COMMITTED', result_version=?
                where actor_id=? and scope=? and command_key=? and outcome='PENDING'
                """,receipt.result().version(),c.actor().userId(),scope(c.actor()),c.key()));
    }

    public void systemRejection(Donation d, Attempt a) {
        db.update("""
                insert into donation_command(id,actor_id,scope,command_key,donation_id,action,expected_version,
                    request_hash,outcome,result_version)
                values(?,?,'SYSTEM',?,?,'REJECT',?,?,'COMMITTED',?)
                """,UUID.randomUUID(),a.attemptId(),d.id(),d.id(),d.version()-1,
                hash(new Command(d.id(),new Actor(a.attemptId(),null),d.id(),Action.REJECT,d.version()-1),null),d.version());
    }

    private static void one(int count) {
        if (count != 1) throw new Failure(OPERATION_PENDING);
    }

    public Optional<Operation> operation(UUID device) {
        return db.query("""
                select d.*,o.attempt_id,o.reservation_id,o.phase,o.transfer_id from donation_operation o
                join donation d on d.id=o.donation_id where o.device_id=? and
                """ + LIVE, (r,i) -> {
            Donation d = row(r,i);
            return new Operation(new Attempt(id(r,"attempt_id"),id(r,"reservation_id"),d.listing(),d.recipientId()),
                    Phase.valueOf(r.getString("phase")),id(r,"transfer_id"));
        },device).stream().findFirst();
    }

    public boolean begin(UUID donation, Attempt a) {
        return db.update("""
                insert into donation_operation(attempt_id,donation_id,device_id,reservation_id,acceptance_id,
                    expected_version,phase)
                select ?,?,?,?,id,expected_version,'RESERVING' from donation_command
                where donation_id=? and action='ACCEPT' and outcome='PENDING' on conflict do nothing
                """,a.attemptId(),donation,a.listing().deviceId(),a.reservationId(),donation)==1;
    }

    public void guard(UUID donation, Attempt a, Phase phase) {
        var ids = db.queryForList("""
                select attempt_id from donation_operation where donation_id=? and attempt_id=? and phase=?
                and suspended_at is null for update
                """,UUID.class,donation,a.attemptId(),phase.name());
        one(ids.size());
    }

    public void checkPending(Command c, Attempt a) {
        one(db.queryForList("""
                select o.attempt_id from donation_operation o join donation_command c
                on c.id in (o.acceptance_id,o.receipt_id) where o.attempt_id=? and c.actor_id=? and c.scope=?
                and c.command_key=? and c.outcome='PENDING' and o.suspended_at is null
                """,UUID.class,a.attemptId(),c.actor().userId(),scope(c.actor()),c.key()).size());
    }

    public void phase(Attempt a, Phase phase) {
        if (phase==Phase.ABORTED) {
            one(db.update("""
                    update donation_command c set outcome='ABORTED',error_code=coalesce(o.last_error_code,'INELIGIBLE')
                    from donation_operation o where o.acceptance_id=c.id and o.attempt_id=? and c.outcome='PENDING'
                    """,a.attemptId()));
        }
        one(db.update("""
                update donation_operation set phase=?,updated_at=clock_timestamp(),attempts=0,
                next_attempt_at=clock_timestamp() where attempt_id=? and suspended_at is null
                """,phase.name(),a.attemptId()));
    }

    public void recordReceiptIntent(Command c, Transfer t) {
        one(db.update("""
                update donation_operation o set receipt_id=c.id,receipt_actor_id=c.actor_id,
                  receipt_at=clock_timestamp(),transfer_id=?,phase='CLOSING',updated_at=clock_timestamp(),
                  attempts=0,next_attempt_at=clock_timestamp()+interval '30 seconds'
                from donation_command c where c.donation_id=o.donation_id and c.actor_id=? and c.scope=?
                  and c.command_key=? and o.attempt_id=? and o.phase='ACTIVE'
                """, t.transferId(),c.actor().userId(),scope(c.actor()),c.key(),t.attempt().attemptId()));
    }

    public void recordClosure(Transfer t, Closure evidence) {
        Attempt a = t.attempt();
        Listing l = a.listing();
        var proof = json.createObjectNode().put("attemptId",a.attemptId().toString())
                .put("publicationId",l.publicationId().toString()).put("deviceId",l.deviceId().toString())
                .put("donorId",l.donorId().toString()).put("reservationId",a.reservationId().toString())
                .put("listingVersion",l.listingVersion()).put("ownershipRevision",l.ownershipRevision())
                .put("state","CLOSED").put("changedAt",evidence.changedAt().toString());
        one(db.update("""
                update donation_operation set closure_proof=cast(? as jsonb),
                    phase='TRANSFERRING',updated_at=clock_timestamp(),next_attempt_at=clock_timestamp()+interval '30 seconds',
                    attempts=0 where attempt_id=? and transfer_id=? and phase='CLOSING' and closure_proof is null
                """,proof.toString(),a.attemptId(),t.transferId()));
    }

    public void recordTransfer(Proof proof) {
        one(db.update("""
                update donation_operation set transfer_proof=cast(? as jsonb),phase='DONE',updated_at=clock_timestamp()
                where transfer_id=? and attempt_id=? and phase='TRANSFERRING' and closure_proof is not null
                  and transfer_proof is null
                """,json.valueToTree(proof).toString(),proof.transfer().transferId(),proof.transfer().attempt().attemptId()));
    }

    public UUID receiptActor(Transfer t) {
        return db.queryForObject("select receipt_actor_id from donation_operation where transfer_id=?",UUID.class,t.transferId());
    }

    public void completeReceipt(Transfer t, long version) {
        one(db.update("""
                update donation_command set outcome='COMMITTED',result_version=?
                where id=(select receipt_id from donation_operation where transfer_id=?) and outcome='PENDING'
                """,version,t.transferId()));
    }

    public void abandon(Attempt a, Error code) {
        db.update("""
                update donation_operation set phase='RELEASING',last_error_code=?,attempts=0,
                updated_at=clock_timestamp(),next_attempt_at=clock_timestamp()
                where attempt_id=? and phase in ('RESERVING','HOLDING') and suspended_at is null
                """,code.name(),a.attemptId());
    }

    public void suspend(Attempt a, Error code) {
        if (db.update("""
                update donation_operation set suspended_at=clock_timestamp(),last_error_code=?
                where attempt_id=? and phase in ('RESERVING','HOLDING','ACTIVE','RELEASING','CLOSING','TRANSFERRING')
                and suspended_at is null
                """,code.name(),a.attemptId())==1) Signals.alert("recovery",code.name());
    }
}
