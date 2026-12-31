package com.reboot.recycling;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
class RecyclingStore {
    static final String TOPIC = "recycling.status-changed.v1";
    private final JdbcTemplate db;
    private final ObjectMapper json;

    RecyclingStore(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID id(ResultSet row, String column) throws SQLException {
        return row.getObject(column, UUID.class);
    }

    private static RecyclingRequest request(ResultSet row, int index) throws SQLException {
        return new RecyclingRequest(id(row, "id"), id(row, "device_id"), id(row, "owner_id"),
                id(row, "provider_organization_id"), id(row, "publication_id"),
                (Long) row.getObject("listing_version"), consentAt(row),
                row.getLong("ownership_revision"), id(row, "consent_id"),
                id(row, "reservation_id"), id(row, "coordination_id"), id(row, "completion_id"),
                RecyclingStatus.valueOf(row.getString("status")), row.getLong("version"), row.getString("notes"),
                row.getObject("created_at", OffsetDateTime.class), row.getObject("updated_at", OffsetDateTime.class));
    }

    private static Instant consentAt(ResultSet row) throws SQLException {
        OffsetDateTime value = row.getObject("consent_at", OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    @Transactional(readOnly = true)
    Optional<RecyclingRequest> find(UUID recyclingId) {
        return db.query("select * from recycling_requests where id=?", RecyclingStore::request, recyclingId)
                .stream().findFirst();
    }

    @Transactional(readOnly = true)
    boolean activeRequest(UUID deviceId) {
        return Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from recycling_requests where device_id=?
                    and status in ('REQUESTED','ACCEPTED','RECEIVED','PROCESSING'))
                """, Boolean.class, deviceId));
    }

    @Transactional(readOnly = true)
    Optional<RecyclingOperation> operation(UUID deviceId) {
        return db.query("""
                select * from recycling_operations where device_id=? and phase not in ('DONE','ABORTED')
                order by created_at desc,id desc limit 1
                """, (row, index) -> new RecyclingOperation(id(row, "id"), id(row, "command_id"),
                id(row, "recycling_id"), id(row, "device_id"), id(row, "owner_id"),
                id(row, "provider_organization_id"), row.getLong("ownership_revision"), id(row, "consent_id"),
                id(row, "reservation_id"), id(row, "publication_coordination_id"), id(row, "completion_id"),
                RecyclingOperation.Type.valueOf(row.getString("operation_type")), row.getString("phase"),
                row.getString("confirmed_evidence"), row.getInt("attempts"),
                row.getObject("next_attempt_at", OffsetDateTime.class),
                row.getObject("exhausted_at", OffsetDateTime.class)), deviceId).stream().findFirst();
    }

    @Transactional
    void lock(UUID deviceId) {
        lockWithinTransaction(deviceId);
    }

    @Transactional
    RecyclingRequest create(RecyclingRequest request, RecyclingHistory history, OutboxEvent event) {
        lockWithinTransaction(request.deviceId());
        db.update("""
                insert into recycling_requests(id,device_id,owner_id,provider_organization_id,publication_id,
                    listing_version,consent_at,ownership_revision,consent_id,reservation_id,coordination_id,
                    completion_id,status,version,notes,created_at,updated_at)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, request.id(), request.deviceId(), request.ownerId(), request.providerOrganizationId(),
                request.publicationId(), request.listingVersion(), request.consentAt(), request.ownershipRevision(),
                request.consentId(), request.reservationId(), request.coordinationId(),
                request.completionId(), request.status().name(), request.version(), request.notes(), request.createdAt(),
                request.updatedAt());
        saveHistory(history);
        append(event);
        return request;
    }

    @Transactional
    RecyclingRequest transition(UUID recyclingId, long expectedVersion, RecyclingStatus target,
                                RecyclingHistory.ActorSide actorSide, UUID eventId) {
        RecyclingRequest current = find(recyclingId)
                .orElseThrow(() -> new IllegalArgumentException("Recycling request not found"));
        lockWithinTransaction(current.deviceId());
        current = find(recyclingId).orElseThrow(() -> new IllegalArgumentException("Recycling request not found"));
        if (current.version() != expectedVersion) {
            throw new OptimisticLockingFailure("Recycling request version changed");
        }
        RecyclingLifecycle.requireTransition(current.status(), target);
        long nextVersion = expectedVersion + 1;
        int updated = db.update("""
                update recycling_requests set status=?,version=?,updated_at=clock_timestamp()
                where id=? and version=?
                """, target.name(), nextVersion, recyclingId, expectedVersion);
        if (updated != 1) {
            throw new OptimisticLockingFailure("Recycling request version changed");
        }
        OffsetDateTime occurredAt = db.queryForObject("select updated_at from recycling_requests where id=?",
                OffsetDateTime.class, recyclingId);
        saveHistory(new RecyclingHistory(UUID.randomUUID(), recyclingId, nextVersion, current.status(), target,
                actorSide, occurredAt));
        append(new OutboxEvent(eventId, recyclingId, nextVersion, TOPIC,
                payload(eventId, recyclingId, current.deviceId(), nextVersion, current.status(), target, occurredAt), occurredAt,
                null, 0, null, null));
        Signals.transition(current.status(), target);
        return new RecyclingRequest(current.id(), current.deviceId(), current.ownerId(), current.providerOrganizationId(),
                current.publicationId(), current.listingVersion(), current.consentAt(), current.ownershipRevision(),
                current.consentId(), current.reservationId(), current.coordinationId(),
                current.completionId(), target, nextVersion, current.notes(), current.createdAt(), occurredAt);
    }

    @Transactional
    boolean recordCommand(RecyclingCommand command) {
        return db.update("""
                insert into recycling_commands(id,actor_id,actor_scope,idempotency_key,command_type,
                    request_fingerprint,recycling_id,status,response_status,response_payload,created_at,updated_at)
                values(?,?,?,?,?,?,?,?,?,cast(? as jsonb),clock_timestamp(),clock_timestamp())
                on conflict (actor_id,actor_scope,idempotency_key) do nothing
                """, command.id(), command.actorId(), command.actorScope(), command.idempotencyKey(),
                command.commandType(), command.requestFingerprint(), command.recyclingId(), command.status().name(),
                command.responseStatus(), command.responsePayload()) == 1;
    }

    @Transactional(readOnly = true)
    Optional<RecyclingCommand> command(UUID actorId, String actorScope, UUID key) {
        return db.query("""
                select * from recycling_commands where actor_id=? and actor_scope=? and idempotency_key=?
                """, (row, index) -> new RecyclingCommand(id(row, "id"), id(row, "actor_id"),
                row.getString("actor_scope"), id(row, "idempotency_key"), row.getString("command_type"),
                row.getString("request_fingerprint"), id(row, "recycling_id"),
                RecyclingCommand.Status.valueOf(row.getString("status")),
                (Integer) row.getObject("response_status"), row.getString("response_payload")),
                actorId, actorScope, key).stream().findFirst();
    }

    @Transactional
    void finishCommand(UUID actorId, String actorScope, UUID key, RecyclingCommand.Status status,
                       Integer responseStatus, String responsePayload) {
        int updated = db.update("""
                update recycling_commands set status=?,response_status=?,response_payload=cast(? as jsonb),
                    updated_at=clock_timestamp()
                where actor_id=? and actor_scope=? and idempotency_key=? and status='PENDING'
                """, status.name(), responseStatus, responsePayload, actorId, actorScope, key);
        if (updated != 1) {
            throw new IllegalStateException("Command is not pending");
        }
    }

    @Transactional
    boolean beginOperation(RecyclingOperation operation) {
        return db.update("""
                insert into recycling_operations(id,command_id,recycling_id,device_id,owner_id,
                    provider_organization_id,ownership_revision,consent_id,reservation_id,
                    publication_coordination_id,completion_id,operation_type,phase,confirmed_evidence,
                    attempts,next_attempt_at,exhausted_at,created_at,updated_at)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb),?,?,?,clock_timestamp(),clock_timestamp())
                on conflict do nothing
                """, operation.id(), operation.commandId(), operation.recyclingId(), operation.deviceId(),
                operation.ownerId(), operation.providerOrganizationId(), operation.ownershipRevision(),
                operation.consentId(), operation.reservationId(), operation.publicationCoordinationId(),
                operation.completionId(), operation.operationType().name(), operation.phase(),
                operation.confirmedEvidence(), operation.attempts(), operation.nextAttemptAt(), operation.exhaustedAt()) == 1;
    }

    @Transactional
    void operationPhase(UUID operationId, String phase, String evidence) {
        int updated = db.update("""
                update recycling_operations set phase=?,confirmed_evidence=cast(? as jsonb),
                    updated_at=clock_timestamp(),attempts=0,next_attempt_at=clock_timestamp()
                where id=? and phase not in ('DONE','ABORTED')
                """, phase, evidence, operationId);
        if (updated != 1) {
            throw new OptimisticLockingFailure("Recycling operation phase changed");
        }
    }

    @Transactional
    int retryableOperations() {
        return db.update("""
                update recycling_operations set attempts=attempts+1,
                  next_attempt_at=now()+make_interval(secs=>least(300,power(2,attempts))),
                  exhausted_at=case when attempts>=9 then now() end,
                  updated_at=clock_timestamp()
                where phase not in ('DONE','ABORTED') and exhausted_at is null
                  and (next_attempt_at is null or next_attempt_at<=now())
                """);
    }

    @Transactional
    int abortUnconfirmedOperations() {
        return db.update("""
                update recycling_operations o set phase='ABORTED',updated_at=clock_timestamp()
                where o.phase in ('CONSENT_PENDING','RESERVING','HOLDING','RELEASING_DEVICE','RELEASING_PUBLICATION','REVOKING_CONSENT')
                  and o.created_at<=now()-interval '5 minutes' and o.exhausted_at is null
                  and not exists (select 1 from recycling_requests r
                    where r.id=o.recycling_id and r.status in ('RECEIVED','PROCESSING','COMPLETED'))
                """);
    }

    @Transactional
    void attachRequest(UUID commandId, UUID recyclingId) {
        db.update("update recycling_operations set recycling_id=?,updated_at=clock_timestamp() where command_id=?",
                recyclingId, commandId);
        db.update("update recycling_commands set recycling_id=?,updated_at=clock_timestamp() where id=?",
                recyclingId, commandId);
    }

    @Transactional(readOnly = true)
    List<RecyclingHistory> history(UUID recyclingId) {
        return db.query("""
                select * from recycling_history where recycling_id=? order by version
                """, (row, index) -> new RecyclingHistory(id(row, "id"), id(row, "recycling_id"),
                row.getLong("version"), row.getString("from_status") == null ? null
                : RecyclingStatus.valueOf(row.getString("from_status")),
                RecyclingStatus.valueOf(row.getString("to_status")),
                RecyclingHistory.ActorSide.valueOf(row.getString("actor_side")),
                row.getObject("occurred_at", OffsetDateTime.class)), recyclingId);
    }

    private void saveHistory(RecyclingHistory history) {
        db.update("""
                insert into recycling_history(id,recycling_id,version,from_status,to_status,actor_side,occurred_at)
                values(?,?,?,?,?,?,?)
                """, history.id(), history.recyclingId(), history.version(),
                history.fromStatus() == null ? null : history.fromStatus().name(), history.toStatus().name(),
                history.actorSide().name(), history.occurredAt());
    }

    private void append(OutboxEvent event) {
        db.update("""
                insert into recycling_outbox(id,aggregate_id,aggregate_version,event_type,payload,created_at,
                    processed_at,attempts,next_attempt_at,exhausted_at)
                values(?,?,?,?,cast(? as jsonb),?,?,?,?,?)
                """, event.id(), event.aggregateId(), event.aggregateVersion(), event.eventType(), event.payload(),
                event.createdAt(), event.processedAt(), event.attempts(), event.nextAttemptAt(), event.exhaustedAt());
    }

    private void lockWithinTransaction(UUID deviceId) {
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))", row -> { }, deviceId.toString());
        db.query("select id from recycling_requests where device_id=? order by id for update", row -> { }, deviceId);
    }

    private String payload(UUID eventId, UUID recyclingId, UUID deviceId, long version, RecyclingStatus from,
                           RecyclingStatus to, OffsetDateTime occurredAt) {
        var body = json.createObjectNode().put("eventId", eventId.toString())
                .put("eventType", TOPIC).put("occurredAt", occurredAt.toInstant().toString());
        body.putObject("data").put("recyclingId", recyclingId.toString()).put("deviceId", deviceId.toString())
                .put("version", version).put("fromStatus", from == null ? null : from.name()).put("toStatus", to.name());
        return body.toString();
    }

    static class OptimisticLockingFailure extends RuntimeException {
        OptimisticLockingFailure(String message) {
            super(message);
        }
    }
}
