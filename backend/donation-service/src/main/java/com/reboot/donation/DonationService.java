package com.reboot.donation;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.reboot.donation.Donation.Listing;
import com.reboot.donation.Donation.Status;

import static com.reboot.donation.Donation.Status.*;
import static com.reboot.donation.DonationService.Action.*;
import static com.reboot.donation.DonationService.Phase.*;
import static com.reboot.donation.DonationService.Error.*;

@org.springframework.stereotype.Service
final class DonationService {
    enum Action { CREATE, ACCEPT, REJECT, CANCEL, DELIVER, CONFIRM_RECEIPT }
    enum Phase { RESERVING, HOLDING, ACTIVE, RELEASING, CLOSING, TRANSFERRING, DONE, ABORTED }
    enum Error { FORBIDDEN, NOT_FOUND, INVALID_TRANSITION, VERSION_CONFLICT, OPERATION_PENDING,
        KEY_REUSED, INELIGIBLE, DEPENDENCY_UNAVAILABLE, BAD_REQUEST, VALIDATION_FAILED, UNAUTHORIZED,
        DEVICE_RESERVED, EVIDENCE_MISMATCH, INTERNAL_ERROR }

    static class Failure extends RuntimeException {
        final Error code;
        Failure(Error code) { super(code.name()); this.code = code; }
        int status() {
            return switch (code) {
                case BAD_REQUEST -> 400;
                case UNAUTHORIZED -> 401;
                case FORBIDDEN -> 403;
                case NOT_FOUND -> 404;
                case VALIDATION_FAILED, INELIGIBLE -> 422;
                case DEPENDENCY_UNAVAILABLE, EVIDENCE_MISMATCH -> 503;
                case INTERNAL_ERROR -> 500;
                default -> 409;
            };
        }
    }

    // Actor identity is resolved from the validated principal, separately from request data.
    record Actor(UUID userId, UUID organizationId) {}
    record Profile(String status, String classification, String category, boolean globalAdmin) {}
    record Membership(String organizationType, String organizationStatus, String membershipStatus, String role) {}
    record Request(UUID publicationId, String purpose) {}
    record Command(UUID key, Actor actor, UUID donationId, Action action, long expectedVersion) {}
    record Receipt(Command command, Donation result, Error failure) {
        Receipt(Command command, Donation result) { this(command,result,null); }
    }
    record Attempt(UUID attemptId, UUID reservationId, Listing listing, UUID recipientId) {}
    record Transfer(UUID transferId, Attempt attempt) {}
    record Closure(Attempt attempt, java.time.Instant changedAt) {}
    record Proof(Transfer transfer, String outcome, long oldRevision, long newRevision, java.time.Instant committedAt) {}
    record Operation(Attempt attempt, Phase phase, UUID transferId) {}
    record Event(UUID eventId, UUID donationId, long version, Status from, Status to, String reason) {}

    interface Access {
        Profile profile(UUID userId);
        Membership membership(Actor actor);
        boolean activeInstitution(UUID organizationId);
    }

    interface Repository {
        Donation find(UUID id);
        List<Donation> otherRequests(UUID deviceId, UUID selectedId);
        Optional<Receipt> receipt(Actor actor, UUID key);
        Optional<Donation> creation(Actor actor, UUID key, Request request);
        Optional<UUID> latest(UUID device);
        void lock(UUID device);
        void start(Command command, Request request);
        void checkPending(Command command, Attempt attempt);
        void guard(UUID donationId, Attempt attempt, Phase phase);
        void history(Event event, UUID actor);
        void systemRejection(Donation rejected, Attempt winner);
        UUID receiptActor(Transfer transfer);
        void completeReceipt(Transfer transfer, long version);
        void suspend(Attempt attempt, Error code);
        void abandon(Attempt attempt, Error code);
        Optional<Operation> operation(UUID deviceId);
        boolean begin(UUID donationId, Attempt attempt);
        void phase(Attempt attempt, Phase phase);
        void recordReceiptIntent(Command command, Transfer transfer);
        void recordClosure(Transfer transfer, Closure proof);
        void recordTransfer(Proof proof);
        void save(Donation donation);
        void finish(Receipt receipt);
    }

    interface Device {
        boolean eligible(Listing listing);
        void requireOwner(Listing listing);
        void reserve(Attempt attempt, Actor donor);
        boolean active(Attempt attempt);
        void release(Attempt attempt);
        boolean released(Attempt attempt);
        Optional<Proof> transfer(Transfer transfer, Actor recipient);
        Optional<Proof> lookup(Transfer transfer);
    }

    interface Publication {
        Optional<Listing> eligibleDonation(UUID publicationId);
        void hold(Attempt attempt);
        boolean held(Attempt attempt);
        void release(Attempt attempt);
        boolean released(Attempt attempt);
        void close(Attempt attempt);
        Optional<Closure> closed(Attempt attempt);
    }

    interface Outbox {
        void append(Event event);
    }

    private final Repository repo;
    private final Access access;
    private final Device device;
    private final Publication publication;
    private final Outbox outbox;
    private final LocalCommit local;

    DonationService(Repository repository, Access access, Device device, Publication publication, Outbox outbox) {
        this(repository, access, device, publication, outbox, new LocalCommit());
    }

    @org.springframework.beans.factory.annotation.Autowired
    DonationService(Repository repository, Access access, Device device, Publication publication, Outbox outbox,
                    LocalCommit local) {
        this.repo = repository;
        this.access = access;
        this.device = device;
        this.publication = publication;
        this.outbox = outbox;
        this.local = local;
    }

    void authorize(Actor actor, boolean write) {
        Profile profile = access.profile(actor.userId());
        if (!"ACTIVE".equals(profile.status()) || !"VERIFIED".equals(profile.classification())) throw fail(FORBIDDEN);
        if (actor.organizationId() == null) {
            if (!"INDIVIDUAL".equals(profile.category())) throw fail(FORBIDDEN);
        } else {
            if (!"ORGANIZATIONAL".equals(profile.category())) throw fail(FORBIDDEN);
            Membership m = access.membership(actor);
            if (m == null || !"INSTITUTION".equals(m.organizationType()) || !"ACTIVE".equals(m.organizationStatus())
                    || !"ACTIVE".equals(m.membershipStatus()) || !("OWNER".equals(m.role()) || "ADMIN".equals(m.role())
                    || (!write && "MEMBER".equals(m.role())))) throw fail(FORBIDDEN);
        }
        Signals.count("authorization", "allowed");
    }

    private static Failure fail(Error error) { return new Failure(error); }

    private Donation party(Actor actor, UUID id, boolean write) {
        authorize(actor, write);
        Donation d = repo.find(id);
        if (actor.organizationId() == null ? !actor.userId().equals(d.listing().donorId())
                : !actor.organizationId().equals(d.recipientId()) || actor.userId().equals(d.listing().donorId())) {
            throw fail(NOT_FOUND);
        }
        return d;
    }

    Donation read(Actor actor, UUID id) { return party(actor, id, false); }

    record Created(Donation donation, boolean fresh) {}

    Donation create(Actor actor, UUID key, Request request) {
        return submit(actor, key, request).donation();
    }

    Created submit(Actor actor, UUID key, Request request) {
        authorize(actor, true);
        if (actor.organizationId() == null) throw fail(FORBIDDEN);
        if (request.publicationId() == null || request.purpose() == null || request.purpose().indexOf(0) >= 0)
            throw fail(VALIDATION_FAILED);
        String purpose = request.purpose().strip();
        if (purpose.isEmpty() || purpose.codePointCount(0, purpose.length()) > 1000) throw fail(VALIDATION_FAILED);
        Request normalized = new Request(request.publicationId(), purpose);
        var prior = repo.creation(actor, key, normalized);
        if (prior.isPresent()) return new Created(prior.get(), false);
        Listing listing = publication.eligibleDonation(request.publicationId()).orElseThrow(() -> fail(INELIGIBLE));
        if (actor.userId().equals(listing.donorId())) throw fail(FORBIDDEN);
        UUID deviceId = listing.deviceId();
        Optional<UUID> last = repo.latest(deviceId);
        if (!device.eligible(listing) || publication.eligibleDonation(request.publicationId())
                .filter(listing::equals).isEmpty()) throw fail(INELIGIBLE);
        return local.run(() -> {
            repo.lock(deviceId);
            var concurrent = repo.creation(actor, key, normalized);
            if (concurrent.isPresent()) return new Created(concurrent.get(), false);
            if (!last.equals(repo.latest(deviceId)) || repo.operation(deviceId).isPresent()) throw fail(OPERATION_PENDING);
            var result = new Donation(UUID.randomUUID(), listing, actor.organizationId(), actor.userId(),
                    purpose, REQUESTED, 1);
            var command = new Command(key, actor, result.id(), CREATE, 0);
            persist(result, null, actor.userId(), null);
            repo.start(command, normalized);
            repo.finish(new Receipt(command, result));
            return new Created(result, true);
        });
    }

    Donation execute(Command c) {
        Donation d = party(c.actor(), c.donationId(), true);
        try {
            return decide(c,d);
        } catch (Failure failure) {
            // A matching request may have committed between the initial lookup and the device lock.
            if (failure.code!=VERSION_CONFLICT && failure.code!=OPERATION_PENDING) throw failure;
            var raced = repo.receipt(c.actor(),c.key());
            if (raced.isEmpty()) throw failure;
            Receipt receipt = raced.get();
            if (!receipt.command().equals(c)) throw fail(KEY_REUSED);
            if (receipt.failure()!=null) throw fail(receipt.failure());
            if (receipt.result()!=null) return receipt.result();
            throw failure;
        }
    }

    private Donation decide(Command c, Donation d) {
        var prior = repo.receipt(c.actor(), c.key());
        if (prior.isPresent()) {
            if (!prior.get().command().equals(c)) throw fail(KEY_REUSED);
            if (prior.get().failure() != null) throw fail(prior.get().failure());
            if (prior.get().result() != null) return prior.get().result();
            Operation op = operation(d);
            repo.checkPending(c, op.attempt());
            if (c.action() == ACCEPT) return acquire(d, c, op, true);
            if (c.action() == CONFIRM_RECEIPT) return confirm(d, c, op, true);
            throw fail(OPERATION_PENDING);
        }
        if (d.version() != c.expectedVersion()) throw fail(VERSION_CONFLICT);
        boolean donor = c.actor().organizationId() == null;
        boolean valid = switch (d.status()) {
            case REQUESTED -> c.action() == ACCEPT || c.action() == REJECT || c.action() == CANCEL;
            case ACCEPTED -> c.action() == CANCEL || c.action() == DELIVER;
            case DELIVERED -> c.action() == CONFIRM_RECEIPT;
            default -> false;
        };
        if (!valid) throw fail(INVALID_TRANSITION);
        if (switch (c.action()) {
            case ACCEPT, REJECT, DELIVER -> !donor;
            case CANCEL -> d.status() == REQUESTED && donor;
            case CONFIRM_RECEIPT -> donor;
            default -> true;
        }) throw fail(FORBIDDEN);

        UUID deviceId = d.listing().deviceId();
        if (d.status() == REQUESTED) {
            if (c.action() == REJECT) device.requireOwner(d.listing());
            if (c.action() == ACCEPT) {
                if (repo.operation(deviceId).isPresent()) throw fail(OPERATION_PENDING);
                if (!device.eligible(d.listing()) || !access.activeInstitution(d.recipientId())
                        || publication.eligibleDonation(d.listing().publicationId()).filter(d.listing()::equals).isEmpty())
                    throw fail(INELIGIBLE);
                Attempt a = new Attempt(UUID.randomUUID(), UUID.randomUUID(), d.listing(), d.recipientId());
                local.run(() -> {
                    repo.lock(deviceId);
                    repo.start(c, null);
                    if (!repo.begin(d.id(), a)) throw fail(OPERATION_PENDING);
                    return null;
                });
                return acquire(d, c, new Operation(a, RESERVING, null), false);
            }
            return local.run(() -> {
                repo.lock(deviceId);
                if (repo.operation(deviceId).isPresent()) throw fail(OPERATION_PENDING);
                repo.start(c, null);
                return commit(c, d, c.action() == CANCEL ? CANCELLED : REJECTED);
            });
        }

        Operation op = operation(d);
        if (op.phase() != ACTIVE) throw fail(OPERATION_PENDING);
        Attempt a = op.attempt();
        if (c.action() == CANCEL) {
            if (donor && !device.active(a)) throw fail(INELIGIBLE);
            return local.run(() -> {
                repo.lock(deviceId);
                repo.guard(d.id(), a, ACTIVE);
                repo.start(c, null);
                repo.phase(a, RELEASING);
                return commit(c, d, CANCELLED);
            });
        }
        try {
            if (!device.active(a) || !publication.held(a)) throw fail(EVIDENCE_MISMATCH);
        } catch (Failure failure) {
            if (failure.code==EVIDENCE_MISMATCH) repo.suspend(a,failure.code);
            throw failure;
        }
        if (!access.activeInstitution(d.recipientId())) throw fail(INELIGIBLE);
        if (c.action() == DELIVER) {
            return local.run(() -> {
                repo.lock(deviceId);
                repo.guard(d.id(), a, ACTIVE);
                repo.start(c, null);
                return commit(c, d, DELIVERED);
            });
        }
        Transfer transfer = new Transfer(UUID.randomUUID(), a);
        local.run(() -> {
            repo.lock(deviceId);
            repo.guard(d.id(), a, ACTIVE);
            repo.start(c, null);
            repo.recordReceiptIntent(c, transfer);
            return null;
        });
        return confirm(d, c, new Operation(a, CLOSING, transfer.transferId()), false);
    }

    private Operation operation(Donation d) {
        return repo.operation(d.listing().deviceId()).filter(o -> o.attempt().listing().equals(d.listing())
                && o.attempt().recipientId().equals(d.recipientId())).orElseThrow(() -> fail(OPERATION_PENDING));
    }

    private Donation acquire(Donation d, Command c, Operation op, boolean resume) {
        Attempt a = op.attempt();
        if (op.phase() == RELEASING) return d;
        if (op.phase() != RESERVING && op.phase() != HOLDING) throw fail(OPERATION_PENDING);
        try {
            boolean active = resume && device.active(a);
            boolean held = resume && publication.held(a);
            if (!active) {
                if (held || op.phase() == HOLDING) throw fail(EVIDENCE_MISMATCH);
                device.reserve(a, c.actor());
                if (!device.active(a)) return d;
            }
            if (op.phase() == RESERVING) {
                guarded(d, a, RESERVING, () -> repo.phase(a, HOLDING));
            }
            if (!held) {
                publication.hold(a);
                if (!publication.held(a)) return d;
            }
            authorize(c.actor(), true);
            if (!access.activeInstitution(d.recipientId())) throw fail(INELIGIBLE);
        } catch (Failure failure) {
            if (failure.code == DEPENDENCY_UNAVAILABLE) return d;
            if (failure.code == EVIDENCE_MISMATCH) repo.suspend(a, failure.code);
            else if (failure.code != OPERATION_PENDING) repo.abandon(a, failure.code);
            throw failure;
        }
        return local.run(() -> {
            repo.lock(a.listing().deviceId());
            repo.guard(d.id(), a, HOLDING);
            repo.phase(a, ACTIVE);
            Donation winner = commit(c, d, ACCEPTED);
            for (Donation sibling : repo.otherRequests(a.listing().deviceId(), d.id())) {
                Donation rejected = next(sibling, REJECTED);
                persist(rejected, REQUESTED, null, "OTHER_SELECTED");
                repo.systemRejection(rejected, a);
            }
            return winner;
        });
    }

    private void guarded(Donation d, Attempt a, Phase phase, Runnable write) {
        local.run(() -> {
            repo.lock(a.listing().deviceId());
            repo.guard(d.id(), a, phase);
            write.run();
            return null;
        });
    }

    void release(UUID id) {
        Donation d = repo.find(id);
        Operation op = operation(d);
        if (op.phase() != RELEASING || !(d.status() == CANCELLED || d.status() == REQUESTED))
            throw fail(INVALID_TRANSITION);
        Attempt a = op.attempt();
        guarded(d, a, RELEASING, () -> {});
        device.release(a);
        if (!device.released(a)) throw fail(DEPENDENCY_UNAVAILABLE);
        publication.release(a);
        if (!publication.released(a)) throw fail(DEPENDENCY_UNAVAILABLE);
        guarded(d, a, RELEASING, () -> repo.phase(a, d.status() == CANCELLED ? DONE : ABORTED));
    }

    private Donation confirm(Donation d, Command c, Operation op, boolean resume) {
        Transfer t = new Transfer(op.transferId(), op.attempt());
        try {
            if (op.phase() == CLOSING) {
                Optional<Closure> closure = resume ? publication.closed(t.attempt()) : Optional.empty();
                if (closure.isEmpty()) {
                    publication.close(t.attempt());
                    closure = publication.closed(t.attempt());
                }
                if (closure.isEmpty()) return d;
                saveClosure(d,t,closure.get());
            } else if (op.phase() != TRANSFERRING) throw fail(OPERATION_PENDING);
            if (resume) {
                var existing = device.lookup(t);
                if (existing.isPresent()) return complete(d, t, existing.get());
            }
            guarded(d, t.attempt(), TRANSFERRING, () -> {});
            return device.transfer(t, c.actor()).map(proof -> complete(d, t, proof)).orElse(d);
        } catch (Failure failure) {
            if (failure.code == DEPENDENCY_UNAVAILABLE) return d;
            if (failure.code != OPERATION_PENDING) repo.suspend(t.attempt(), failure.code);
            throw failure;
        }
    }

    private void saveClosure(Donation d, Transfer t, Closure proof) {
        if (!t.attempt().equals(proof.attempt()) || proof.changedAt()==null) throw fail(EVIDENCE_MISMATCH);
        guarded(d,t.attempt(),CLOSING,() -> repo.recordClosure(t,proof));
    }

    Donation reconcile(UUID id) {
        Donation d = repo.find(id);
        Operation op = operation(d);
        if (d.status() != DELIVERED || (op.phase() != CLOSING && op.phase() != TRANSFERRING))
            throw fail(INVALID_TRANSITION);
        Transfer t = new Transfer(op.transferId(), op.attempt());
        if (op.phase() == CLOSING) {
            var closure = publication.closed(t.attempt());
            if (closure.isEmpty()) return d;
            saveClosure(d,t,closure.get());
        }
        return device.lookup(t).map(proof -> complete(d, t, proof)).orElse(d);
    }

    private Donation complete(Donation d, Transfer expected, Proof proof) {
        if (proof.committedAt()==null || !expected.equals(proof.transfer()) || !"COMMITTED".equals(proof.outcome())
                || proof.oldRevision() != d.listing().ownershipRevision() || proof.newRevision() != proof.oldRevision()+1) {
            repo.suspend(expected.attempt(), EVIDENCE_MISMATCH);
            return d;
        }
        Donation result = next(d, COMPLETED);
        guarded(d, expected.attempt(), TRANSFERRING, () -> {
            repo.recordTransfer(proof);
            persist(result, DELIVERED, repo.receiptActor(expected), null);
            repo.completeReceipt(expected, result.version());
        });
        return result;
    }

    private Donation commit(Command command, Donation before, Status status) {
        Donation result = next(before, status);
        persist(result, before.status(), command.actor().userId(), null);
        repo.finish(new Receipt(command, result));
        return result;
    }

    private static Donation next(Donation d, Status status) {
        return new Donation(d.id(), d.listing(), d.recipientId(), d.requesterId(), d.purpose(), status, d.version()+1);
    }

    private void persist(Donation result, Status from, UUID actor, String reason) {
        repo.save(result);
        Event event = new Event(UUID.randomUUID(), result.id(), result.version(), from, result.status(), reason);
        repo.history(event, actor);
        outbox.append(event);
        Signals.committed(event);
    }
}
