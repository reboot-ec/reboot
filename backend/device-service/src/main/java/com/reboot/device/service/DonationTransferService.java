package com.reboot.device.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.reboot.device.exception.DeviceApiException;
import com.reboot.device.exception.DeviceBusinessException;
import com.reboot.device.exception.DeviceNotFoundException;
import com.reboot.device.model.DeviceChangeType;
import com.reboot.device.model.DeviceHistory;
import com.reboot.device.model.DeviceReservation.Binding;
import com.reboot.device.model.DeviceStatus;
import com.reboot.device.repository.DeviceHistoryRepository;
import com.reboot.device.repository.DeviceRepository;
import com.reboot.device.repository.ReservationRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

@Service
public class DonationTransferService {
    public record Snapshot(UUID deviceId, UUID ownerUserId, UUID ownerOrganizationId, long ownershipRevision,
                           DeviceStatus status, boolean reserved) {}
    public record Proof(UUID transferId, UUID reservationId, UUID deviceId, UUID donorId, UUID recipientOrganizationId,
                        long oldRevision, long newRevision, Instant committedAt, String outcome) {}
    public record Result(Proof proof, boolean created) {}

    private final DeviceRepository devices;
    private final ReservationRepository reservations;
    private final DeviceHistoryRepository history;
    private final DeviceAccessClient access;
    private final JdbcTemplate jdbc;

    public DonationTransferService(DeviceRepository devices, ReservationRepository reservations,
                                   DeviceHistoryRepository history, DeviceAccessClient access, JdbcTemplate jdbc) {
        this.devices = devices;
        this.reservations = reservations;
        this.history = history;
        this.access = access;
        this.jdbc = jdbc;
    }

    @Transactional
    public Snapshot snapshot(UUID id, UUID reservationId, UUID operationId) {
        var device = devices.lockById(id).orElseThrow(DeviceNotFoundException::new);
        if (reservationId != null || operationId != null) {
            if (reservationId == null || operationId == null || !Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(select 1 from device_reservations
                        where device_id=? and reservation_id=? and operation_id=? and purpose='DONATION'
                        and state='ACTIVE' and requester_id=? and ownership_revision=? and consent_at is not null)
                    """, Boolean.class, id, reservationId, operationId, device.getOwnerUserId(),
                    device.getOwnershipRevision()))) {
                throw new DeviceBusinessException("RESERVATION_MISMATCH", "Expected active donation reservation.");
            }
        }
        return new Snapshot(id, device.getOwnerUserId(), device.getOwnerOrganizationId(),
                device.getOwnershipRevision(), device.getStatus(), devices.reserved(id));
    }

    @Transactional
    public Result transfer(Binding binding, UUID transferId, boolean write, UUID actor, String token) {
        var device = devices.lockById(binding.deviceId()).orElseThrow(DeviceNotFoundException::new);
        var reservation = reservations.lock(binding.reservationId()).orElseThrow(DonationTransferService::absent);
        reservation.verify(binding);
        var existing = evidence(transferId);
        if (existing != null) {
            if (!existing.reservationId().equals(binding.reservationId())) {
                throw new DeviceBusinessException("RESERVATION_MISMATCH", "Transfer binding differs.");
            }
            return new Result(existing, false);
        }
        if (!write) throw absent();
        if (actor == null || token == null) {
            throw new DeviceApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Receipt credentials required.");
        }
        reservation.requireConsent();
        if (actor.equals(binding.requesterId()) || !binding.requesterId().equals(device.getOwnerUserId())
                || device.getOwnerOrganizationId() != null) throw DeviceAccessClient.forbidden();
        if (device.getStatus() != DeviceStatus.ACTIVE) {
            throw new DeviceBusinessException("DEVICE_ARCHIVED", "Device is archived.");
        }
        if (device.getOwnershipRevision() != binding.ownershipRevision()) {
            throw new DeviceBusinessException("OWNERSHIP_REVISION_CONFLICT", "Ownership revision changed.");
        }
        access.requireRecipient(binding.recipientOrganizationId(), actor, token);
        device.donateTo(binding.recipientOrganizationId());
        devices.saveAndFlush(device);
        jdbc.update("""
                insert into device_transfers(transfer_id,reservation_id,actor_id,old_revision,new_revision)
                values (?,?,?,?,?)
                """, transferId, binding.reservationId(), actor, binding.ownershipRevision(), device.getOwnershipRevision());
        Proof proof = evidence(transferId);
        var changes = JsonNodeFactory.instance.objectNode();
        changes.putArray("fields").add("ownerUserId").add("ownerOrganizationId").add("ownershipRevision");
        history.saveAndFlush(new DeviceHistory(device, DeviceChangeType.OWNERSHIP_TRANSFERRED, actor,
                changes, proof.committedAt().atOffset(ZoneOffset.UTC)));
        reservation.complete(proof.committedAt());
        return new Result(proof, true);
    }

    // The immutable party IDs come from the original reservation, never from the current owner.
    private Proof evidence(UUID id) {
        return jdbc.query("""
                select t.*, r.device_id, r.requester_id, r.recipient_organization_id
                from device_transfers t join device_reservations r using (reservation_id)
                where transfer_id=?
                """, (rs, row) -> new Proof(id, rs.getObject("reservation_id", UUID.class),
                rs.getObject("device_id", UUID.class), rs.getObject("requester_id", UUID.class),
                rs.getObject("recipient_organization_id", UUID.class), rs.getLong("old_revision"),
                rs.getLong("new_revision"), rs.getTimestamp("committed_at").toInstant(), "COMMITTED"), id)
                .stream().findFirst().orElse(null);
    }

    private static DeviceApiException absent() {
        return new DeviceApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Reservation or proof not found.");
    }
}
