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

    protected DeviceReservation() {}

    public record Binding(UUID reservationId, UUID deviceId, String purpose, UUID operationId,
                          UUID requesterId, String serviceSubject) {}

    public void verify(Binding binding) {
        if (!binding.equals(new Binding(reservationId, deviceId, purpose, operationId, requesterId, serviceSubject))) {
            throw new DeviceBusinessException("RESERVATION_MISMATCH", "Reservation binding differs.");
        }
    }

    public void replay(boolean acquire) {
        if (acquire && !"ACTIVE".equals(state)) {
            throw new DeviceBusinessException("RESERVATION_CLOSED", "Reservation is closed.");
        }
        if (!acquire && "ACTIVE".equals(state)) {
            state = "RELEASED";
            closedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        }
    }
}
