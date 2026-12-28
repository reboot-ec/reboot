package com.reboot.device.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.reboot.device.exception.DeviceApiException;
import com.reboot.device.model.*;
import com.reboot.device.repository.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneOffset;
import java.util.UUID;

@Service
public class RecyclingService {
    public record Binding(UUID deviceId, UUID reservationId, UUID operationId, UUID ownerUserId, long ownershipRevision) {}
    public record Consent(UUID reservationId, UUID deviceId, UUID ownerUserId, long ownershipRevision, String state, java.time.Instant consentAt) {}
    public record Completion(UUID completionId, UUID reservationId, UUID deviceId, UUID operationId,
                             UUID ownerUserId, long ownershipRevision, UUID coordinationId, java.time.Instant committedAt) {}

    private final DeviceRepository devices;
    private final ReservationRepository reservations;
    private final DeviceHistoryRepository history;
    private final JdbcTemplate jdbc;
    private final PublicationClosureClient closure;

    public RecyclingService(DeviceRepository devices, ReservationRepository reservations, DeviceHistoryRepository history,
                            JdbcTemplate jdbc, PublicationClosureClient closure) {
        this.devices = devices; this.reservations = reservations; this.history = history;
        this.jdbc = jdbc; this.closure = closure;
    }

    @Transactional(readOnly = true)
    public Device recyclingEligibility(UUID id, UUID owner, long revision) {
        var device = devices.findById(id).orElseThrow(() -> new DeviceApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Device not found."));
        validateOwner(device, owner, revision);
        if (device.getStatus() != DeviceStatus.ACTIVE) throw conflict("DEVICE_INELIGIBLE", "Device is not active.");
        return device;
    }

    @Transactional
    public Consent consent(Binding b, boolean create) {
        var device = devices.lockById(b.deviceId()).orElseThrow(() -> new DeviceApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Device not found."));
        validateOwner(device, b.ownerUserId(), b.ownershipRevision());
        if (create && device.getStatus() != DeviceStatus.ACTIVE) throw conflict("DEVICE_INELIGIBLE", "Device is not active.");
        var row = reservations.findById(b.reservationId());
        if (create && row.isEmpty()) {
            reservations.insert(b.reservationId(), b.deviceId(), "RECYCLING", b.operationId(), b.ownerUserId(), "recycling-service", true, null, b.ownershipRevision());
            row = reservations.findById(b.reservationId());
        }
        var reservation = row.orElseThrow(() -> new DeviceApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Reservation not found."));
        reservation.verify(new DeviceReservation.Binding(b.reservationId(), b.deviceId(), "RECYCLING", b.operationId(), b.ownerUserId(), "recycling-service", null, b.ownershipRevision()));
        if (!create) reservation.cancelRecyclingConsent();
        return new Consent(b.reservationId(), b.deviceId(), b.ownerUserId(), b.ownershipRevision(), reservation.getState(), reservation.getConsentAt());
    }

    @Transactional(readOnly = true)
    public Consent readConsent(Binding b) {
        var reservation = reservations.findById(b.reservationId()).orElseThrow(() -> new DeviceApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Reservation not found."));
        reservation.verify(new DeviceReservation.Binding(b.reservationId(), b.deviceId(), "RECYCLING", b.operationId(), b.ownerUserId(), "recycling-service", null, b.ownershipRevision()));
        return new Consent(b.reservationId(), b.deviceId(), b.ownerUserId(), b.ownershipRevision(), reservation.getState(), reservation.getConsentAt());
    }

    @Transactional
    public Completion complete(UUID completionId, UUID deviceId, Binding b, UUID coordinationId) {
        var device = devices.lockById(deviceId).orElseThrow(() -> new DeviceApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Device not found."));
        var existing = findCompletion("completion_id", completionId);
        var operation = findCompletion("device_id = ? AND operation_id", deviceId, b.operationId());
        if (existing != null || operation != null) {
            Completion p = existing != null ? existing : operation;
            if (!p.completionId().equals(completionId) || !p.reservationId().equals(b.reservationId())
                    || !p.deviceId().equals(deviceId) || !p.operationId().equals(b.operationId())
                    || !p.ownerUserId().equals(b.ownerUserId()) || p.ownershipRevision() != b.ownershipRevision()
                    || !p.coordinationId().equals(coordinationId)) {
                throw conflict("RESERVATION_MISMATCH", "Completion binding differs.");
            }
            return p;
        }
        validateOwner(device, b.ownerUserId(), b.ownershipRevision());
        if (device.getStatus() != DeviceStatus.ACTIVE) throw conflict("DEVICE_INELIGIBLE", "Device is not active.");
        var reservation = reservations.lock(b.reservationId()).orElseThrow(() -> new DeviceApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Reservation not found."));
        reservation.verify(new DeviceReservation.Binding(b.reservationId(), deviceId, "RECYCLING", b.operationId(), b.ownerUserId(), "recycling-service", null, b.ownershipRevision()));
        reservation.requireRecyclingConsent();
        var proof = closure.get(deviceId, coordinationId, b.operationId(), b.ownerUserId(), b.ownershipRevision(), b.reservationId());
        if (!deviceId.equals(proof.deviceId()) || !coordinationId.equals(proof.coordinationId()) || !b.operationId().equals(proof.operationId())
                || !b.ownerUserId().equals(proof.ownerUserId()) || !Long.valueOf(b.ownershipRevision()).equals(proof.ownershipRevision())
                || !b.reservationId().equals(proof.reservationId()) || !"CLOSED".equals(proof.state())
                || proof.consentAt() == null || !reservation.getConsentAt().toString().equals(proof.consentAt()))
            throw conflict("CLOSURE_MISMATCH", "Publication closure does not match recycling.");
        device.setStatus(DeviceStatus.RECYCLED);
        devices.saveAndFlush(device);
        var committed = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        jdbc.update("insert into device_recycling_completions(completion_id,device_id,reservation_id,operation_id,owner_user_id,ownership_revision,coordination_id,consent_at,committed_at) values (?,?,?,?,?,?,?,?,?)",
                completionId, deviceId, b.reservationId(), b.operationId(), b.ownerUserId(), b.ownershipRevision(), coordinationId, java.time.Instant.parse(proof.consentAt()), committed);
        reservation.complete(committed);
        var fields = JsonNodeFactory.instance.objectNode(); fields.putArray("fields").add("status");
        history.saveAndFlush(new DeviceHistory(device, DeviceChangeType.RECYCLED, b.ownerUserId(), fields, committed.atOffset(ZoneOffset.UTC)));
        return new Completion(completionId, b.reservationId(), deviceId, b.operationId(), b.ownerUserId(), b.ownershipRevision(), coordinationId, committed);
    }

    private Completion findCompletion(String predicate, Object... args) {
        String sql = "select completion_id,reservation_id,device_id,operation_id,owner_user_id,ownership_revision,coordination_id,committed_at "
                + "from device_recycling_completions where " + predicate;
        return jdbc.query(sql, (rs, n) -> new Completion(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getLong(6),
                rs.getObject(7, UUID.class), rs.getTimestamp(8).toInstant()), args).stream().findFirst().orElse(null);
    }

    private static void validateOwner(Device d, UUID owner, long revision) { if (!owner.equals(d.getOwnerUserId()) || d.getOwnerOrganizationId() != null || d.getOwnershipRevision() != revision) throw conflict("OWNERSHIP_REVISION_CONFLICT", "Ownership changed."); }
    private static DeviceApiException conflict(String code, String message) { return new DeviceApiException(HttpStatus.CONFLICT, code, message); }
}
