package com.reboot.donation;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.reboot.donation.Donation.Listing;
import com.reboot.donation.Donation.Status;

final class DonationService {
    enum Action { CREATE, ACCEPT, REJECT, CANCEL, DELIVER, CONFIRM_RECEIPT }
    enum Phase { RESERVING, HOLDING, ACTIVE, RELEASING, CLOSING, TRANSFERRING, DONE, ABORTED }
    enum Error { FORBIDDEN, NOT_FOUND, INVALID_TRANSITION, VERSION_CONFLICT, OPERATION_PENDING,
        KEY_REUSED, INELIGIBLE, DEPENDENCY_UNAVAILABLE }

    static final class Failure extends RuntimeException {
        final Error code;
        Failure(Error code) { this.code = code; }
    }

    // Actor identity is resolved from the validated principal, separately from request data.
    record Actor(UUID userId, UUID organizationId) {}
    record Profile(String status, String classification, String category, boolean globalAdmin) {}
    record Membership(String organizationType, String organizationStatus, String membershipStatus, String role) {}
    record Request(UUID publicationId, String purpose) {}
    record Command(UUID key, Actor actor, UUID donationId, Action action, long expectedVersion) {}
    record Receipt(Command command, Donation result) {}
    record Attempt(UUID attemptId, UUID reservationId, Listing listing, UUID recipientId) {}
    record Transfer(UUID transferId, Attempt attempt) {}
    record Proof(Transfer transfer, String outcome, long oldRevision, long newRevision) {}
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
        Optional<Receipt> receipt(UUID key);
        Optional<Operation> operation(UUID deviceId);
        boolean begin(UUID donationId, Attempt attempt);
        void phase(Attempt attempt, Phase phase);
        void recordReceiptIntent(Command command, Transfer transfer);
        void recordClosure(Transfer transfer);
        void recordTransfer(Proof proof);
        void save(Donation donation);
        void finish(Receipt receipt);
    }

    interface Device {
        boolean eligible(Listing listing);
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
        boolean closed(Attempt attempt);
    }

    interface Outbox {
        void append(Event event);
    }

    DonationService(Repository repository, Access access, Device device, Publication publication, Outbox outbox) {
        // RED only. No adapters or application behavior yet.
    }

    Donation create(Actor actor, UUID key, Request request) {
        throw new UnsupportedOperationException("REBOOT-74 RED: create");
    }

    Donation read(Actor actor, UUID id) {
        throw new UnsupportedOperationException("REBOOT-74 RED: read");
    }

    Donation execute(Command command) {
        throw new UnsupportedOperationException("REBOOT-74 RED: execute");
    }

    void release(UUID donationId) {
        throw new UnsupportedOperationException("REBOOT-74 RED: release");
    }

    Donation reconcile(UUID donationId) {
        throw new UnsupportedOperationException("REBOOT-74 RED: reconcile");
    }
}
