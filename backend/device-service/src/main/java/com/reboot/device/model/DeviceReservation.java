package com.reboot.device.model;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.reboot.device.exception.DeviceBusinessException;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "device_reservations")
@JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY)
public class DeviceReservation {
    @Id private UUID reservationId;
    @Column(updatable = false) private UUID deviceId;
    @Column(updatable = false) private String purpose;
    @Column(updatable = false) private UUID operationId;
    @Column(updatable = false) private UUID requesterId;
    @Column(updatable = false) private String serviceSubject;
    @Column(updatable = false) private Instant createdAt;
    @Column(updatable = false) private Instant acquiredAt;
    private Instant closedAt;
    private String state;
    @Column(updatable = false) @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private UUID recipientOrganizationId;
    @Column(updatable = false) @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Long ownershipRevision;
    @Column(updatable = false) @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private Instant consentAt;

    @Column(updatable = false) @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private UUID providerOrganizationId;
    @Column(updatable = false) @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private UUID consentId;

    public void requireConsent() {
        if (!"DONATION".equals(purpose) || !"ACTIVE".equals(state) || consentAt == null) {
            throw new DeviceBusinessException("CONSENT_REQUIRED", "Active donation consent required.");
        }
    }

    public void complete(Instant committedAt) {
        requireConsent();
        state = "COMPLETED";
        closedAt = committedAt;
    }

    protected DeviceReservation() {}

    public record Binding(UUID reservationId, UUID deviceId, String purpose, UUID operationId,
                          UUID requesterId, String serviceSubject, UUID recipientOrganizationId, Long ownershipRevision,
                          UUID providerOrganizationId, UUID consentId) {
        public Binding(UUID reservationId, UUID deviceId, String purpose, UUID operationId, UUID requesterId,
                       String serviceSubject, UUID recipientOrganizationId, Long ownershipRevision) {
            this(reservationId, deviceId, purpose, operationId, requesterId, serviceSubject,
                    recipientOrganizationId, ownershipRevision, null, null);
        }
    }

    public void verify(Binding binding) {
        if (!binding.equals(new Binding(reservationId, deviceId, purpose, operationId, requesterId, serviceSubject,
                recipientOrganizationId, ownershipRevision, providerOrganizationId, consentId))) {
            throw new DeviceBusinessException("RESERVATION_MISMATCH", "Reservation binding differs.");
        }
    }

    public void replay(boolean acquire) {
        if ("COMPLETED".equals(state) || (acquire && !"ACTIVE".equals(state))) {
            throw new DeviceBusinessException("RESERVATION_CLOSED", "Reservation is closed.");
        }
        if (!acquire && "ACTIVE".equals(state)) {
            state = "RELEASED";
            closedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        }
    }
}
