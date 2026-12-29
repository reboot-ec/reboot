package com.reboot.recycling;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Service
class RecyclingService {
    enum Action { ACCEPT, REJECT, RECEIVE, PROCESS, COMPLETE, CANCEL }
    enum Error { BAD_REQUEST, FORBIDDEN, NOT_FOUND, INVALID_TRANSITION, VERSION_CONFLICT, OPERATION_PENDING,
        KEY_REUSED, INELIGIBLE, EVIDENCE_MISMATCH, DEPENDENCY_UNAVAILABLE, UNAUTHORIZED, INTERNAL_ERROR }

    static class Failure extends RuntimeException {
        final Error code;

        Failure(Error code) {
            super(code.name());
            this.code = code;
        }

        int status() {
            return switch (code) {
                case BAD_REQUEST -> 400;
                case UNAUTHORIZED -> 401;
                case FORBIDDEN -> 403;
                case NOT_FOUND -> 404;
                case INVALID_TRANSITION, INELIGIBLE -> 422;
                case DEPENDENCY_UNAVAILABLE -> 503;
                case INTERNAL_ERROR -> 500;
                default -> 409;
            };
        }
    }

    record Actor(UUID userId, UUID organizationId) {}
    record Profile(String status, String classificationStatus, String accountCategory) {}
    record Membership(String organizationType, String organizationStatus, String membershipStatus, String role) {}
    record CreateRequest(UUID deviceId, UUID providerOrganizationId, String notes, UUID publicationId) {
        CreateRequest(UUID deviceId, UUID providerOrganizationId, String notes) {
            this(deviceId, providerOrganizationId, notes, null);
        }
    }
    record Command(UUID key, Actor actor, UUID recyclingId, Action action, long expectedVersion) {}
    record Created(RecyclingRequest request, boolean fresh, String pendingAction) {
        Created(RecyclingRequest request, boolean fresh) { this(request, fresh, null); }
    }

    private final RecyclingStore store;
    private final RecyclingSecurity security;
    private final Directory directory;
    private final DeviceClient device;
    private final PublicationClient publication;
    private final LocalCommit local;

    RecyclingService(RecyclingStore store, RecyclingSecurity security, Directory directory,
                     DeviceClient device, PublicationClient publication) {
        this(store, security, directory, device, publication, new LocalCommit());
    }

    @org.springframework.beans.factory.annotation.Autowired
    RecyclingService(RecyclingStore store, RecyclingSecurity security, Directory directory,
                     DeviceClient device, PublicationClient publication, LocalCommit local) {
        this.store = store;
        this.security = security;
        this.directory = directory;
        this.device = device;
        this.publication = publication;
        this.local = local;
    }

    Created submit(Actor actor, UUID key, CreateRequest request) {
        if (actor == null || key == null || request == null || request.deviceId() == null
                || request.providerOrganizationId() == null || request.notes() == null) throw fail(Error.BAD_REQUEST);
        authorize(actor, true);
        if (actor.organizationId() != null) throw fail(Error.FORBIDDEN);
        String notes = request.notes().strip();
        if (notes.isEmpty() || notes.indexOf(0) >= 0 || notes.codePointCount(0, notes.length()) > 1000) {
            throw fail(Error.BAD_REQUEST);
        }
        CreateRequest normalized = new CreateRequest(request.deviceId(), request.providerOrganizationId(), notes,
                request.publicationId());
        String scope = scope(actor);
        String fingerprint = fingerprint("POST:/api/v1/recycling|" + scope + "|" + normalized.deviceId() + "|"
                + normalized.providerOrganizationId() + "|" + normalized.publicationId() + "|" + notes);
        Optional<RecyclingCommand> prior = store.command(actor.userId(), scope, key);
        if (prior.isPresent()) {
            RecyclingCommand existing = prior.get();
            if (!"CREATE".equals(existing.commandType()) || !fingerprint.equals(existing.requestFingerprint())) {
                throw fail(Error.KEY_REUSED);
            }
            UUID completedId = existing.recyclingId() == null ? responseId(existing.responsePayload()) : existing.recyclingId();
            if (completedId != null && existing.status() == RecyclingCommand.Status.SUCCEEDED) {
                return new Created(store.find(completedId).orElseThrow(() -> fail(Error.NOT_FOUND)), false);
            }
            if (existing.status() == RecyclingCommand.Status.PENDING) return resumeCreation(actor, key, normalized, existing);
            throw fail(Error.OPERATION_PENDING);
        }
        if (store.activeRequest(normalized.deviceId())) throw fail(Error.OPERATION_PENDING);
        if (!directory.activeRecyclingCenter(normalized.providerOrganizationId())) throw fail(Error.INELIGIBLE);
        DeviceClient.Eligibility eligibility = device.eligibility(normalized.deviceId(), actor.userId());
        if (eligibility == null || eligibility.ownerOrganizationId() != null
                || !"ACTIVE".equals(eligibility.status()) || eligibility.reserved()) throw fail(Error.INELIGIBLE);
        Long listingVersion = normalized.publicationId() == null ? null
                : publication.eligibility(normalized.publicationId()).listingVersion();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        RecyclingRequest requestRecord = new RecyclingRequest(UUID.randomUUID(), normalized.deviceId(), actor.userId(),
                normalized.providerOrganizationId(), normalized.publicationId(), listingVersion, null,
                eligibility.ownershipRevision(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), RecyclingStatus.REQUESTED, 1, notes, now, now);
        RecyclingCommand command = new RecyclingCommand(UUID.randomUUID(), actor.userId(), scope, key,
                "CREATE", fingerprint, null, RecyclingCommand.Status.PENDING, null, null);
        RecyclingOperation planned = operation(requestRecord, command.id(), RecyclingOperation.Type.CREATE,
                "CONSENT_PENDING", "{}");
        RecyclingOperation operation = new RecyclingOperation(requestRecord.id(), planned.commandId(), null,
                planned.deviceId(), planned.ownerId(), planned.providerOrganizationId(), planned.ownershipRevision(),
                planned.consentId(), planned.reservationId(), planned.publicationCoordinationId(), planned.completionId(),
                planned.operationType(), planned.phase(), planned.confirmedEvidence(), planned.attempts(),
                planned.nextAttemptAt(), planned.exhaustedAt());
        local.run(() -> {
            store.lock(normalized.deviceId());
            if (store.activeRequest(normalized.deviceId()) || store.operation(normalized.deviceId()).isPresent()) {
                throw fail(Error.OPERATION_PENDING);
            }
            if (!store.recordCommand(command) || !store.beginOperation(operation)) throw fail(Error.OPERATION_PENDING);
            return null;
        });
        RecyclingRequest consentedRequest;
        try {
            Instant consentAt = device.registerConsent(requestRecord, actor);
            consentedRequest = new RecyclingRequest(requestRecord.id(), requestRecord.deviceId(), requestRecord.ownerId(),
                    requestRecord.providerOrganizationId(), requestRecord.publicationId(), requestRecord.listingVersion(),
                    consentAt, requestRecord.ownershipRevision(), requestRecord.consentId(), requestRecord.reservationId(),
                    requestRecord.coordinationId(), requestRecord.completionId(), requestRecord.status(), requestRecord.version(),
                    requestRecord.notes(), requestRecord.createdAt(), requestRecord.updatedAt());
        } catch (RecyclingService.Failure dependency) {
            if (dependency.code == Error.DEPENDENCY_UNAVAILABLE) return new Created(requestRecord, true, "CONSENT");
            throw dependency;
        }
        local.run(() -> {
            store.lock(normalized.deviceId());
            store.create(consentedRequest, new RecyclingHistory(UUID.randomUUID(), consentedRequest.id(), 1, null,
                    RecyclingStatus.REQUESTED, RecyclingHistory.ActorSide.REQUESTER, now),
                    event(consentedRequest, null, RecyclingStatus.REQUESTED, now));
            store.attachRequest(command.id(), consentedRequest.id());
            store.operationPhase(operation.id(), "DONE", "{\"consent\":\"GRANTED\"}");
            store.finishCommand(actor.userId(), scope, key, RecyclingCommand.Status.SUCCEEDED, 201,
                    "{\"id\":\"" + requestRecord.id() + "\"}");
            return null;
        });
        return new Created(consentedRequest, true);
    }

    RecyclingRequest execute(Command command) {
        if (command == null || command.key() == null || command.actor() == null || command.recyclingId() == null
                || command.action() == null || command.expectedVersion() < 1) throw fail(Error.BAD_REQUEST);
        RecyclingRequest current = party(command.actor(), command.recyclingId(), true);
        String commandFingerprint = fingerprint("POST:/api/v1/recycling/" + command.recyclingId() + "/"
                + command.action().name().toLowerCase(java.util.Locale.ROOT) + "|" + scope(command.actor())
                + "|" + command.expectedVersion());
        Optional<RecyclingCommand> prior = store.command(command.actor().userId(), scope(command.actor()), command.key());
        if (prior.isPresent()) {
            RecyclingCommand existing = prior.get();
            if (!commandFingerprint.equals(existing.requestFingerprint())
                    || !command.action().name().equals(existing.commandType())) throw fail(Error.KEY_REUSED);
            if (existing.status() == RecyclingCommand.Status.SUCCEEDED) return current;
        }
        if (current.version() != command.expectedVersion()) throw fail(Error.VERSION_CONFLICT);
        RecyclingStatus target = target(command.action());
        try {
            RecyclingLifecycle.requireTransition(current.status(), target);
        } catch (IllegalArgumentException invalid) {
            throw fail(Error.INVALID_TRANSITION);
        }
        authorize(command.actor(), true);
        boolean providerAction = command.action() != Action.CANCEL;
        if (providerAction && (command.actor().organizationId() == null
                || !current.providerOrganizationId().equals(command.actor().organizationId()))) throw fail(Error.FORBIDDEN);
        if (command.action() == Action.CANCEL && command.actor().organizationId() != null
                && !current.providerOrganizationId().equals(command.actor().organizationId())) throw fail(Error.NOT_FOUND);
        if ((command.action() == Action.RECEIVE || command.action() == Action.PROCESS)
                && store.operation(current.deviceId()).isPresent()) throw fail(Error.OPERATION_PENDING);
        if (command.action() == Action.ACCEPT || command.action() == Action.CANCEL
                || command.action() == Action.COMPLETE) {
            if (prior.isEmpty()) begin(command, current, commandFingerprint);
        } else if (prior.isEmpty()) {
            recordCommand(command, commandFingerprint, current);
        }
        try {
            if (command.action() == Action.ACCEPT) {
                device.reserve(current);
                Signals.reservation("requested");
                if (!device.active(current)) return current;
                operationPhase(current, "HOLDING", "{\"reservation\":\"ACTIVE\"}");
                if (current.publicationId() != null) {
                    publication.hold(current);
                    if (!publication.held(current)) return current;
                }
                authorize(command.actor(), true);
                if (!directory.activeRecyclingCenter(current.providerOrganizationId())) throw fail(Error.FORBIDDEN);
            } else if (command.action() == Action.RECEIVE || command.action() == Action.PROCESS) {
                if (!device.active(current) || (current.publicationId() != null && !publication.held(current))) {
                    throw fail(Error.INELIGIBLE);
                }
            } else if (command.action() == Action.REJECT) {
                device.revokeConsent(current);
            } else if (command.action() == Action.CANCEL && current.status() == RecyclingStatus.ACCEPTED) {
                device.release(current);
                if (!device.released(current)) return current;
                operationPhase(current, "RELEASING_PUBLICATION", "{\"device\":\"RELEASED\"}");
                if (current.publicationId() != null) {
                    publication.release(current);
                    if (!publication.released(current)) return current;
                }
                operationPhase(current, "REVOKING_CONSENT", "{\"publication\":\"RELEASED\"}");
                device.revokeConsent(current);
            } else if (command.action() == Action.CANCEL) {
                operationPhase(current, "REVOKING_CONSENT", "{}");
                device.revokeConsent(current);
            } else if (command.action() == Action.COMPLETE) {
                UUID closureId;
                if (device.completed(current)) {
                    closureId = current.coordinationId();
                } else {
                    if (current.publicationId() == null) {
                        closureId = current.coordinationId();
                    } else {
                        Optional<PublicationClient.Closure> closure = publication.closure(current);
                        if (closure.isEmpty()) closure = publication.close(current);
                        if (closure.isEmpty()) return current;
                        closureId = closure.get().publicationClosureId();
                    }
                }
                operationPhase(current, "COMPLETING_DEVICE", "{\"publicationClosureId\":\""
                        + closureId + "\"}");
                authorize(command.actor(), true);
                if (!directory.activeRecyclingCenter(current.providerOrganizationId())) throw fail(Error.FORBIDDEN);
                if (!device.completed(current) && !device.complete(current, closureId, command.actor())) return current;
            }
        } catch (Failure dependency) {
            if (dependency.code == Error.DEPENDENCY_UNAVAILABLE) return current;
            throw dependency;
        }
        authorize(command.actor(), true);
        if (command.actor().organizationId() != null
                && !directory.activeRecyclingCenter(current.providerOrganizationId())) throw fail(Error.FORBIDDEN);
        RecyclingHistory.ActorSide side = command.actor().organizationId() == null
                ? RecyclingHistory.ActorSide.REQUESTER : RecyclingHistory.ActorSide.PROVIDER;
        RecyclingRequest before = current;
        try {
            return local.run(() -> {
                store.lock(before.deviceId());
                RecyclingRequest latest = store.find(before.id()).orElseThrow(() -> fail(Error.NOT_FOUND));
                if (latest.version() != command.expectedVersion()) throw fail(Error.VERSION_CONFLICT);
                if ((command.action() == Action.RECEIVE || command.action() == Action.PROCESS)
                        && store.operation(before.deviceId()).isPresent()) throw fail(Error.OPERATION_PENDING);
                RecyclingRequest updated = store.transition(before.id(), command.expectedVersion(), target, side, UUID.randomUUID());
                store.finishCommand(command.actor().userId(), scope(command.actor()), command.key(),
                        RecyclingCommand.Status.SUCCEEDED, 200, "{\"status\":\"" + target + "\"}");
                store.operation(before.deviceId()).ifPresent(op -> store.operationPhase(op.id(), "DONE", "{}"));
                return updated;
            });
        } catch (RecyclingStore.OptimisticLockingFailure stale) {
            throw fail(Error.VERSION_CONFLICT);
        } catch (IllegalArgumentException invalid) {
            throw fail(Error.INVALID_TRANSITION);
        }
    }

    RecyclingRequest read(Actor actor, UUID id) {
        return party(actor, id, false);
    }

    java.util.List<RecyclingHistory> history(Actor actor, UUID id) {
        party(actor, id, false);
        return store.history(id);
    }

    String pendingAction(Command command) {
        return store.command(command.actor().userId(), scope(command.actor()), command.key())
                .filter(row -> row.status() == RecyclingCommand.Status.PENDING)
                .map(row -> row.commandType().toLowerCase(java.util.Locale.ROOT)).orElse(null);
    }

    private Created resumeCreation(Actor actor, UUID key, CreateRequest request, RecyclingCommand command) {
        var operation = store.operation(request.deviceId()).orElseThrow(() -> fail(Error.OPERATION_PENDING));
        if (!command.id().equals(operation.commandId()) || !actor.userId().equals(operation.ownerId())
                || !request.providerOrganizationId().equals(operation.providerOrganizationId())) throw fail(Error.KEY_REUSED);
        RecyclingRequest pending = new RecyclingRequest(operation.id(), operation.deviceId(), operation.ownerId(),
                operation.providerOrganizationId(), operation.ownershipRevision(), operation.consentId(),
                operation.reservationId(), operation.publicationCoordinationId(), operation.completionId(),
                RecyclingStatus.REQUESTED, 1, request.notes(), OffsetDateTime.now(ZoneOffset.UTC),
                OffsetDateTime.now(ZoneOffset.UTC));
        try {
            device.registerConsent(pending, actor);
        } catch (Failure unavailable) {
            if (unavailable.code == Error.DEPENDENCY_UNAVAILABLE) return new Created(pending, false, "CONSENT");
            throw unavailable;
        }
        local.run(() -> {
            store.lock(request.deviceId());
            RecyclingRequest alreadyCreated = store.find(pending.id()).orElse(null);
            if (alreadyCreated != null) return null;
            store.create(pending, new RecyclingHistory(UUID.randomUUID(), pending.id(), 1, null,
                    RecyclingStatus.REQUESTED, RecyclingHistory.ActorSide.REQUESTER, pending.createdAt()),
                    event(pending, null, RecyclingStatus.REQUESTED, pending.createdAt()));
            store.attachRequest(command.id(), pending.id());
            store.operationPhase(operation.id(), "DONE", "{\"consent\":\"GRANTED\"}");
            store.finishCommand(actor.userId(), scope(actor), key, RecyclingCommand.Status.SUCCEEDED, 201,
                    "{\"id\":\"" + pending.id() + "\"}");
            return null;
        });
        return new Created(pending, false);
    }

    private RecyclingRequest party(Actor actor, UUID id, boolean write) {
        authorize(actor, write);
        RecyclingRequest request = store.find(id).orElseThrow(() -> fail(Error.NOT_FOUND));
        boolean requester = actor.organizationId() == null && actor.userId().equals(request.ownerId());
        boolean provider = actor.organizationId() != null && actor.organizationId().equals(request.providerOrganizationId());
        if (!requester && !provider) throw fail(Error.NOT_FOUND);
        return request;
    }

    private void authorize(Actor actor, boolean write) {
        if (actor == null) throw fail(Error.UNAUTHORIZED);
        Profile profile = directory.profile(actor.userId());
        Membership membership = actor.organizationId() == null ? null : directory.membership(actor);
        security.authorize(actor, profile, membership, write);
    }

    private void begin(Command command, RecyclingRequest request, String fingerprint) {
        local.run(() -> {
            store.lock(request.deviceId());
            RecyclingRequest latest = store.find(request.id()).orElseThrow(() -> fail(Error.NOT_FOUND));
            if (latest.version() != command.expectedVersion()) throw fail(Error.VERSION_CONFLICT);
            if (store.operation(request.deviceId()).isPresent()) throw fail(Error.OPERATION_PENDING);
            RecyclingCommand row = new RecyclingCommand(UUID.randomUUID(), command.actor().userId(),
                    scope(command.actor()), command.key(), command.action().name(), fingerprint, request.id(),
                    RecyclingCommand.Status.PENDING, null, null);
            if (!store.recordCommand(row)) throw fail(Error.OPERATION_PENDING);
            RecyclingOperation operation = operation(request, row.id(), operationType(command.action()),
                    phase(command.action()), "{}");
            if (!store.beginOperation(operation)) throw fail(Error.OPERATION_PENDING);
            return null;
        });
    }

    private void recordCommand(Command command, String fingerprint, RecyclingRequest request) {
        local.run(() -> {
            RecyclingCommand row = new RecyclingCommand(UUID.randomUUID(), command.actor().userId(),
                    scope(command.actor()), command.key(), command.action().name(), fingerprint, request.id(),
                    RecyclingCommand.Status.PENDING, null, null);
            if (!store.recordCommand(row)) throw fail(Error.OPERATION_PENDING);
            return null;
        });
    }

    private void operationPhase(RecyclingRequest request, String phase, String evidence) {
        store.operation(request.deviceId()).ifPresent(operation -> store.operationPhase(operation.id(), phase, evidence));
    }

    private RecyclingOperation operation(RecyclingRequest request, UUID commandId, RecyclingOperation.Type type,
                                         String phase, String evidence) {
        return new RecyclingOperation(UUID.randomUUID(), commandId, request.id(), request.deviceId(), request.ownerId(),
                request.providerOrganizationId(), request.ownershipRevision(), request.consentId(),
                request.reservationId(), request.coordinationId(), request.completionId(), type, phase,
                evidence, 0, null, null);
    }

    private static RecyclingOperation.Type operationType(Action action) {
        return switch (action) {
            case ACCEPT -> RecyclingOperation.Type.ACCEPT;
            case CANCEL -> RecyclingOperation.Type.CANCEL;
            case COMPLETE -> RecyclingOperation.Type.COMPLETE;
            default -> throw new IllegalArgumentException("No coordination operation for action");
        };
    }

    private static String phase(Action action) {
        return switch (action) {
            case ACCEPT -> "RESERVING";
            case CANCEL -> "RELEASING_DEVICE";
            case COMPLETE -> "CLOSING_PUBLICATION";
            default -> throw new IllegalArgumentException("No coordination operation for action");
        };
    }

    private static RecyclingStatus target(Action action) {
        return switch (action) {
            case ACCEPT -> RecyclingStatus.ACCEPTED;
            case REJECT -> RecyclingStatus.REJECTED;
            case RECEIVE -> RecyclingStatus.RECEIVED;
            case PROCESS -> RecyclingStatus.PROCESSING;
            case COMPLETE -> RecyclingStatus.COMPLETED;
            case CANCEL -> RecyclingStatus.CANCELLED;
        };
    }

    private static String scope(Actor actor) {
        return actor.organizationId() == null ? "PERSONAL" : actor.organizationId().toString();
    }

    private UUID responseId(String response) {
        if (response == null) return null;
        try {
            int start = response.indexOf("\"id\":\"");
            if (start < 0) return null;
            int valueStart = start + 6;
            int end = response.indexOf('"', valueStart);
            return UUID.fromString(response.substring(valueStart, end));
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static String fingerprint(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private OutboxEvent event(RecyclingRequest request, RecyclingStatus from, RecyclingStatus to,
                              OffsetDateTime occurredAt) {
        UUID eventId = UUID.randomUUID();
        String fromStatus = from == null ? "null" : "\"" + from + "\"";
        String payload = "{\"eventId\":\"" + eventId + "\",\"eventType\":\"" + RecyclingStore.TOPIC
                + "\",\"occurredAt\":\"" + occurredAt.toInstant() + "\",\"data\":{\"recyclingId\":\""
                + request.id() + "\",\"deviceId\":\"" + request.deviceId() + "\",\"version\":"
                + request.version() + ",\"fromStatus\":" + fromStatus + ",\"toStatus\":\"" + to + "\"}}";
        return new OutboxEvent(eventId, request.id(), request.version(), RecyclingStore.TOPIC, payload,
                occurredAt, null, 0, null, null);
    }

    private static Failure fail(Error error) {
        return new Failure(error);
    }
}
