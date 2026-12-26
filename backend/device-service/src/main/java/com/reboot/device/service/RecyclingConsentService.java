package com.reboot.device.service;

import com.reboot.device.exception.DeviceApiException;
import com.reboot.device.exception.DeviceBusinessException;
import com.reboot.device.exception.DeviceNotFoundException;
import com.reboot.device.model.Device;
import com.reboot.device.model.DeviceReservation.Binding;
import com.reboot.device.model.DeviceStatus;
import com.reboot.device.repository.DeviceRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class RecyclingConsentService {
    public record Proof(UUID deviceId, UUID operationId, UUID requesterId, UUID providerOrganizationId,
                        long ownershipRevision, UUID consentId, UUID reservationId, String state,
                        Instant recordedAt) {}
    public record Result(Proof proof, boolean created) {}
    public record Eligibility(UUID ownerUserId, UUID ownerOrganizationId, long ownershipRevision,
                              DeviceStatus status, boolean reserved) {}

    private final DeviceRepository devices;
    private final JdbcTemplate jdbc;

    public RecyclingConsentService(DeviceRepository devices, JdbcTemplate jdbc) {
        this.devices = devices;
        this.jdbc = jdbc;
    }

    @Transactional
    public Eligibility eligibility(UUID deviceId) {
        Device device = lock(deviceId);
        return new Eligibility(device.getOwnerUserId(), device.getOwnerOrganizationId(),
                device.getOwnershipRevision(), device.getStatus(), devices.reserved(deviceId));
    }

    @Transactional
    public Result register(Binding binding) {
        Device device = lock(binding.deviceId());
        if (device.getOwnerOrganizationId() != null || !binding.requesterId().equals(device.getOwnerUserId())) {
            throw DeviceAccessClient.forbidden();
        }
        Proof existing = find(binding.consentId());
        if (existing != null) {
            verify(existing, binding);
            if (!"GRANTED".equals(existing.state())) {
                throw new DeviceBusinessException("CONSENT_REVOKED", "Consent was revoked.");
            }
            return new Result(existing, false);
        }
        if (binding.ownershipRevision() != device.getOwnershipRevision()) {
            throw new DeviceBusinessException("OWNERSHIP_REVISION_CONFLICT", "Ownership revision changed.");
        }
        if (device.getStatus() != DeviceStatus.ACTIVE) {
            throw new DeviceBusinessException("DEVICE_ARCHIVED", "Device is not eligible.");
        }
        boolean created = insert(binding, "GRANTED");
        Proof stored = find(binding.consentId());
        verify(stored, binding);
        return new Result(stored, created);
    }

    @Transactional(readOnly = true)
    public Proof read(Binding binding) {
        Proof proof = find(binding.consentId());
        if (proof == null) {
            throw new DeviceApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Consent not found.");
        }
        verify(proof, binding);
        return proof;
    }

    // Revoking before registration leaves a tombstone, so a delayed registration cannot grant it.
    @Transactional
    public Proof revoke(Binding binding) {
        lock(binding.deviceId());
        insert(binding, "REVOKED");
        verify(find(binding.consentId()), binding);
        jdbc.update("UPDATE device_recycling_consents SET state='REVOKED' WHERE consent_id=?", binding.consentId());
        return find(binding.consentId());
    }

    public void requireGranted(Binding binding) {
        Proof proof = find(binding.consentId());
        if (proof == null || !"GRANTED".equals(proof.state())) {
            throw new DeviceBusinessException("CONSENT_REQUIRED", "Active recycling consent required.");
        }
        verify(proof, binding);
    }

    private Device lock(UUID deviceId) {
        return devices.lockById(deviceId).orElseThrow(DeviceNotFoundException::new);
    }

    private boolean insert(Binding binding, String state) {
        return jdbc.update("""
                INSERT INTO device_recycling_consents (consent_id, device_id, operation_id, requester_id,
                    provider_organization_id, ownership_revision, reservation_id, state)
                VALUES (?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """, binding.consentId(), binding.deviceId(), binding.operationId(), binding.requesterId(),
                binding.providerOrganizationId(), binding.ownershipRevision(), binding.reservationId(), state) == 1;
    }

    private Proof find(UUID consentId) {
        return jdbc.query("SELECT * FROM device_recycling_consents WHERE consent_id=?",
                (rs, row) -> new Proof(rs.getObject("device_id", UUID.class),
                        rs.getObject("operation_id", UUID.class), rs.getObject("requester_id", UUID.class),
                        rs.getObject("provider_organization_id", UUID.class), rs.getLong("ownership_revision"),
                        consentId, rs.getObject("reservation_id", UUID.class), rs.getString("state"),
                        rs.getTimestamp("recorded_at").toInstant()), consentId)
                .stream().findFirst().orElse(null);
    }

    private static void verify(Proof proof, Binding binding) {
        if (!proof.deviceId().equals(binding.deviceId())
                || !proof.operationId().equals(binding.operationId())
                || !proof.requesterId().equals(binding.requesterId())
                || !proof.providerOrganizationId().equals(binding.providerOrganizationId())
                || proof.ownershipRevision() != binding.ownershipRevision()
                || !proof.reservationId().equals(binding.reservationId())) {
            throw new DeviceBusinessException("CONSENT_MISMATCH", "Consent binding differs.");
        }
    }
}
