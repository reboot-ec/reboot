package com.reboot.publication.service.impl;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.reboot.publication.exception.PublicationApiException;
import com.reboot.publication.model.Publication;
import com.reboot.publication.model.PublicationStatus;
import com.reboot.publication.model.PublicationType;
import com.reboot.publication.repository.PublicationRepository;
import com.reboot.publication.service.PublicationAccessClient;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class DonationHoldService {
    public record Eligibility(UUID publicationId, UUID deviceId, UUID ownerUserId, UUID ownerOrganizationId,
                              PublicationType publicationType, PublicationStatus status, boolean aiGenerated,
                              boolean userConfirmed, long version, long ownershipRevision, boolean available) {}
    public record Binding(UUID attemptId, UUID publicationId, UUID deviceId, UUID donorId,
                          long ownershipRevision, long listingVersion, UUID reservationId) {}
    public record Proof(@JsonUnwrapped Binding binding, String state, Instant changedAt) {}
    public enum Command { READ, ACQUIRE, RELEASE, CLOSE, READ_CLOSURE }

    private final PublicationRepository publications;
    private final PublicationAccessClient access;
    private final PublicationServiceImpl lifecycle;
    private final JdbcTemplate jdbc;

    public DonationHoldService(PublicationRepository publications, PublicationAccessClient access,
                               PublicationServiceImpl lifecycle, JdbcTemplate jdbc) {
        this.publications = publications;
        this.access = access;
        this.lifecycle = lifecycle;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Eligibility eligibility(UUID id) {
        Publication p = publications.findById(id).orElseThrow(DonationHoldService::absent);
        requireEligible(p);
        if (p.getHeldAttempt() != null) throw conflict("PUBLICATION_HELD");
        access.verifyDonation(p.getDeviceId(), p.getOwnerUserId(), p.getOwnershipRevision(), null, null);
        return new Eligibility(id, p.getDeviceId(), p.getOwnerUserId(), null, p.getPublicationType(),
                p.getStatus(), p.isAiGenerated(), p.isUserConfirmed(), p.getVersion(), p.getOwnershipRevision(), true);
    }

    private static void requireEligible(Publication p) {
        if (p.getPublicationType() != PublicationType.DONATION || p.getStatus() != PublicationStatus.PUBLISHED
                || p.getDeviceId() == null || p.getOwnerOrganizationId() != null || p.getOwnerUserId() == null
                || p.getOwnershipRevision() == null || (p.isAiGenerated() && !p.isUserConfirmed())) {
            throw conflict("PUBLICATION_INELIGIBLE");
        }
    }

    @Transactional
    public Proof apply(Binding b, Command command) {
        boolean read = command == Command.READ || command == Command.READ_CLOSURE;
        // The attempt key orders concurrent PUT/DELETE, including cancellation before acquisition.
        boolean inserted = false;
        if (command == Command.ACQUIRE || command == Command.RELEASE) {
            inserted = jdbc.update("""
                    insert into donation_holds(attempt_id, publication_id, device_id, donor_id,
                        ownership_revision, listing_version, reservation_id, state)
                    values (?,?,?,?,?,?,?,?) on conflict (attempt_id) do nothing
                    """, b.attemptId(), b.publicationId(), b.deviceId(), b.donorId(), b.ownershipRevision(),
                    b.listingVersion(), b.reservationId(), command == Command.RELEASE ? "RELEASED" : "HELD") == 1;
        }
        Proof proof = load(b, !read);
        if (command == Command.READ_CLOSURE && !"CLOSED".equals(proof.state())) throw absent();
        if (read) return proof;
        if (!inserted || command == Command.RELEASE) {
            if (command == Command.RELEASE && "RELEASED".equals(proof.state())) return proof;
            if (command == Command.CLOSE && "CLOSED".equals(proof.state())) return proof;
            if (!"HELD".equals(proof.state())) throw conflict("HOLD_CLOSED");
            if (command == Command.ACQUIRE) return proof;
        }

        Publication p = publications.lockActive(b.deviceId(), List.of(PublicationStatus.PUBLISHED))
                .orElseThrow(() -> conflict("PUBLICATION_INELIGIBLE"));
        requireEligible(p);
        if (!p.getId().equals(b.publicationId()) || !p.getOwnerUserId().equals(b.donorId())) {
            throw conflict("HOLD_MISMATCH");
        }
        if (p.getOwnershipRevision() != b.ownershipRevision()) throw conflict("OWNERSHIP_REVISION_CONFLICT");
        if (command == Command.ACQUIRE) {
            if (p.getVersion() != b.listingVersion() || p.getHeldAttempt() != null) throw conflict("VERSION_CONFLICT");
            access.verifyDonation(b.deviceId(), b.donorId(), b.ownershipRevision(), b.reservationId(), b.attemptId());
            p.setHeldAttempt(b.attemptId());
            publications.saveAndFlush(p);
            return proof;
        }
        if (!b.attemptId().equals(p.getHeldAttempt()) || p.getVersion() != b.listingVersion() + 1) {
            throw conflict("HOLD_MISMATCH");
        }
        p.setHeldAttempt(null);
        if (command == Command.RELEASE) {
            access.verifyDonation(b.deviceId(), b.donorId(), b.ownershipRevision(), null, null);
            publications.saveAndFlush(p);
        } else {
            lifecycle.closeLocked(p);
        }
        jdbc.update("update donation_holds set state=?, changed_at=statement_timestamp() where attempt_id=?",
                command == Command.RELEASE ? "RELEASED" : "CLOSED", b.attemptId());
        return load(b, false);
    }

    private Proof load(Binding expected, boolean lock) {
        var proof = jdbc.query("select * from donation_holds where attempt_id=?" + (lock ? " for update" : ""),
                (rs, row) -> new Proof(new Binding(expected.attemptId(), rs.getObject("publication_id", UUID.class),
                        rs.getObject("device_id", UUID.class), rs.getObject("donor_id", UUID.class),
                        rs.getLong("ownership_revision"), rs.getLong("listing_version"),
                        rs.getObject("reservation_id", UUID.class)), rs.getString("state"),
                        rs.getTimestamp("changed_at").toInstant()), expected.attemptId())
                .stream().findFirst().orElseThrow(DonationHoldService::absent);
        if (!expected.equals(proof.binding())) throw conflict("HOLD_MISMATCH");
        return proof;
    }

    private static PublicationApiException absent() {
        return new PublicationApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Listing or evidence not found.");
    }

    private static PublicationApiException conflict(String code) {
        return new PublicationApiException(HttpStatus.CONFLICT, code, "Listing or hold conflicts with this operation.");
    }
}
