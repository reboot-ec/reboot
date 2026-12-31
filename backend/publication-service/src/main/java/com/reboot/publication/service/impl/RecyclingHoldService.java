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
public class RecyclingHoldService {
    public record Eligibility(UUID publicationId, UUID deviceId, UUID ownerUserId, PublicationType publicationType,
                              PublicationStatus status, long version, long ownershipRevision, boolean available) {}
    public record Binding(UUID coordinationId, UUID publicationId, UUID deviceId, UUID operationId, UUID ownerUserId,
                          long ownershipRevision, UUID reservationId, long listingVersion, Instant consentAt) {}
    public record Proof(@JsonUnwrapped Binding binding, String state, Instant changedAt) {}
    public enum Command { READ, ACQUIRE, RELEASE, CLOSE, READ_CLOSURE }

    private final PublicationRepository publications;
    private final PublicationAccessClient access;
    private final PublicationServiceImpl lifecycle;
    private final JdbcTemplate jdbc;

    public RecyclingHoldService(PublicationRepository publications, PublicationAccessClient access,
                                PublicationServiceImpl lifecycle, JdbcTemplate jdbc) {
        this.publications = publications; this.access = access; this.lifecycle = lifecycle; this.jdbc = jdbc;
    }

    public Eligibility eligibility(UUID id) {
        Publication p = publications.findById(id).orElseThrow(RecyclingHoldService::absent);
        requireEligible(p);
        if (publications.recyclingHeld(id)) throw conflict("PUBLICATION_HELD");
        access.verifyDevice(p.getDeviceId(), null, p.getOwnerUserId());
        return new Eligibility(id, p.getDeviceId(), p.getOwnerUserId(), p.getPublicationType(), p.getStatus(),
                p.getVersion(), p.getOwnershipRevision(), true);
    }

    public Proof acquire(Binding binding) {
        access.verifyDevice(binding.deviceId(), null, binding.ownerUserId());
        return apply(binding, Command.ACQUIRE);
    }

    @Transactional(readOnly = true)
    public Proof closure(Binding expected) {
        Proof proof = jdbc.query("select * from recycling_holds where coordination_id=?",
                (rs, n) -> new Proof(new Binding(expected.coordinationId(), rs.getObject("publication_id", UUID.class),
                        rs.getObject("device_id", UUID.class), rs.getObject("operation_id", UUID.class),
                        rs.getObject("owner_user_id", UUID.class), rs.getLong("ownership_revision"),
                        rs.getObject("reservation_id", UUID.class), rs.getLong("listing_version"),
                        rs.getTimestamp("consent_at").toInstant()), rs.getString("state"),
                        rs.getTimestamp("changed_at").toInstant()), expected.coordinationId())
                .stream().findFirst().orElseThrow(RecyclingHoldService::absent);
        if (!"CLOSED".equals(proof.state()) || !expected.deviceId().equals(proof.binding().deviceId())
                || !expected.operationId().equals(proof.binding().operationId())
                || !expected.ownerUserId().equals(proof.binding().ownerUserId())
                || expected.ownershipRevision() != proof.binding().ownershipRevision()
                || !expected.reservationId().equals(proof.binding().reservationId())) throw conflict("HOLD_MISMATCH");
        return proof;
    }

    @Transactional
    public Proof apply(Binding b, Command command) {
        boolean read = command == Command.READ || command == Command.READ_CLOSURE;
        if (command == Command.ACQUIRE) {
            Proof existing = findByOperation(b);
            if (existing != null) {
                if (!b.equals(existing.binding())) throw conflict("HOLD_MISMATCH");
                return existing;
            }
        }
        Publication locked = null;
        if (!read) {
            locked = publications.lockActive(b.deviceId(), List.of(PublicationStatus.PUBLISHED))
                    .orElseThrow(() -> conflict("PUBLICATION_INELIGIBLE"));
            requireEligible(locked);
            validate(locked, b);
            if (command == Command.ACQUIRE && locked.getVersion() != b.listingVersion()) {
                throw conflict("VERSION_CONFLICT");
            }
            if (command == Command.ACQUIRE) {
                Proof existing = findByOperation(b);
                if (existing != null) {
                    if (!b.equals(existing.binding())) throw conflict("HOLD_MISMATCH");
                    return existing;
                }
            }
        }
        if (command == Command.ACQUIRE || command == Command.RELEASE) {
            jdbc.update("""
                    insert into recycling_holds(coordination_id,publication_id,device_id,operation_id,owner_user_id,
                        ownership_revision,reservation_id,listing_version,consent_at,state)
                    values (?,?,?,?,?,?,?,?,?,?) on conflict (coordination_id) do nothing
                    """, b.coordinationId(), b.publicationId(), b.deviceId(), b.operationId(), b.ownerUserId(),
                    b.ownershipRevision(), b.reservationId(), b.listingVersion(), b.consentAt(),
                    command == Command.RELEASE ? "RELEASED" : "HELD");
        }
        Proof proof = load(b, !read);
        if (command == Command.READ_CLOSURE && !"CLOSED".equals(proof.state())) throw absent();
        if (read) return proof;
        if (command == Command.ACQUIRE && "HELD".equals(proof.state())) return proof;
        if (command == Command.RELEASE && "RELEASED".equals(proof.state())) return proof;
        if (command == Command.CLOSE && "CLOSED".equals(proof.state())) return proof;
        if (!"HELD".equals(proof.state())) throw conflict("HOLD_CLOSED");

        Publication p = locked;
        if (command == Command.ACQUIRE) {
            if (p.getVersion() != b.listingVersion() || publications.recyclingHeld(p.getId())) {
                throw conflict("VERSION_CONFLICT");
            }
            return proof;
        }
        if (command == Command.RELEASE) {
            jdbc.update("update recycling_holds set state='RELEASED',changed_at=statement_timestamp() where coordination_id=? and state='HELD'", b.coordinationId());
            return load(b, false);
        }
        if (p.getVersion() != b.listingVersion()) throw conflict("VERSION_CONFLICT");
        lifecycle.closeLocked(p);
        jdbc.update("update recycling_holds set state='CLOSED',changed_at=statement_timestamp() where coordination_id=? and state='HELD'", b.coordinationId());
        return load(b, false);
    }

    private Proof load(Binding expected, boolean lock) {
        return jdbc.query("select * from recycling_holds where coordination_id=?" + (lock ? " for update" : ""),
                (rs, n) -> new Proof(new Binding(expected.coordinationId(), rs.getObject("publication_id", UUID.class),
                        rs.getObject("device_id", UUID.class), rs.getObject("operation_id", UUID.class),
                        rs.getObject("owner_user_id", UUID.class), rs.getLong("ownership_revision"),
                        rs.getObject("reservation_id", UUID.class), rs.getLong("listing_version"),
                        rs.getTimestamp("consent_at").toInstant()), rs.getString("state"),
                        rs.getTimestamp("changed_at").toInstant()), expected.coordinationId())
                .stream().findFirst().map(proof -> { if (!expected.equals(proof.binding())) throw conflict("HOLD_MISMATCH"); return proof; })
                .orElseThrow(RecyclingHoldService::absent);
    }

    private Proof findByOperation(Binding expected) {
        return jdbc.query("select * from recycling_holds where publication_id=? and operation_id=?",
                (rs, n) -> new Proof(new Binding(rs.getObject("coordination_id", UUID.class),
                        rs.getObject("publication_id", UUID.class), rs.getObject("device_id", UUID.class),
                        rs.getObject("operation_id", UUID.class), rs.getObject("owner_user_id", UUID.class),
                        rs.getLong("ownership_revision"), rs.getObject("reservation_id", UUID.class),
                        rs.getLong("listing_version"), rs.getTimestamp("consent_at").toInstant()),
                        rs.getString("state"), rs.getTimestamp("changed_at").toInstant()),
                expected.publicationId(), expected.operationId()).stream().findFirst().orElse(null);
    }

    private static void requireEligible(Publication p) {
        if (p.getPublicationType() != PublicationType.RECYCLING || p.getStatus() != PublicationStatus.PUBLISHED
                || p.getDeviceId() == null || p.getOwnerOrganizationId() != null || p.getOwnerUserId() == null
                || p.getOwnershipRevision() == null || p.getOwnershipRevision() < 1) throw conflict("PUBLICATION_INELIGIBLE");
    }

    private static void validate(Publication p, Binding b) {
        if (!p.getId().equals(b.publicationId()) || !p.getDeviceId().equals(b.deviceId())
                || !p.getOwnerUserId().equals(b.ownerUserId())) throw conflict("HOLD_MISMATCH");
        if (!Long.valueOf(b.ownershipRevision()).equals(p.getOwnershipRevision())) throw conflict("OWNERSHIP_REVISION_CONFLICT");
    }
    private static PublicationApiException absent() { return new PublicationApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Recycling hold or evidence not found."); }
    private static PublicationApiException conflict(String code) { return new PublicationApiException(HttpStatus.CONFLICT, code, "Recycling hold conflicts with this operation."); }
}
