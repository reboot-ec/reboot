package com.reboot.device.repository;

import com.reboot.device.model.DeviceReservation;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

public interface ReservationRepository extends Repository<DeviceReservation, UUID> {
    Optional<DeviceReservation> findById(UUID id);

    // A competing device can claim the same global ID. Never merge over its binding.
    @Modifying
    @Query(value = """
            INSERT INTO device_reservations
            (reservation_id, device_id, purpose, operation_id, requester_id, service_subject,
             recipient_organization_id, ownership_revision, consent_at, state, created_at, acquired_at, closed_at,
             provider_organization_id, consent_id)
            VALUES (:id, :device, :purpose, :operation, :requester, :subject, :recipient, :revision,
                    CASE WHEN :acquire AND :purpose = 'DONATION' THEN statement_timestamp() END,
                    CASE WHEN :acquire THEN 'ACTIVE' ELSE 'CANCELLED' END, statement_timestamp(),
                    CASE WHEN :acquire THEN statement_timestamp() END,
                    CASE WHEN NOT :acquire THEN statement_timestamp() END,
                    :provider, :consent)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int insert(UUID id, UUID device, String purpose, UUID operation, UUID requester, String subject, boolean acquire,
               UUID recipient, Long revision, UUID provider, UUID consent);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from DeviceReservation r where r.reservationId = :id")
    Optional<DeviceReservation> lock(UUID id);
}
