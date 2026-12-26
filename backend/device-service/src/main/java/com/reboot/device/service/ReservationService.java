package com.reboot.device.service;

import com.reboot.device.exception.DeviceApiException;
import com.reboot.device.exception.DeviceBusinessException;
import com.reboot.device.exception.DeviceNotFoundException;
import com.reboot.device.model.DeviceReservation;
import com.reboot.device.model.DeviceReservation.Binding;
import com.reboot.device.model.DeviceStatus;
import com.reboot.device.repository.DeviceRepository;
import com.reboot.device.repository.ReservationRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {
    private final DeviceRepository devices;
    private final ReservationRepository reservations;

    private final RecyclingConsentService consents;

    public ReservationService(DeviceRepository devices, ReservationRepository reservations,
                              RecyclingConsentService consents) {
        this.consents = consents;
        this.devices = devices;
        this.reservations = reservations;
    }

    public record Result(DeviceReservation reservation, boolean created) {}

    @Transactional(readOnly = true)
    public Result read(Binding binding) {
        var row = reservations.findById(binding.reservationId()).orElseThrow(() ->
                new DeviceApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Reservation not found."));
        row.verify(binding);
        return new Result(row, false);
    }

    @Transactional
    public Result write(Binding binding, boolean acquire) {
        var device = devices.lockById(binding.deviceId()).orElseThrow(DeviceNotFoundException::new);
        var existing = reservations.findById(binding.reservationId());
        existing.ifPresent(row -> row.verify(binding));
        if (acquire && (device.getOwnerOrganizationId() != null
                || !binding.requesterId().equals(device.getOwnerUserId()))) {
            throw DeviceAccessClient.forbidden();
        }
        if (acquire && binding.ownershipRevision() != null
                && binding.ownershipRevision() != device.getOwnershipRevision()) {
            throw new DeviceBusinessException("OWNERSHIP_REVISION_CONFLICT", "Ownership revision changed.");
        }
        if (existing.isPresent()) {
            existing.get().replay(acquire);
            return new Result(existing.get(), false);
        }
        if (acquire && device.getStatus() != DeviceStatus.ACTIVE) {
            throw new DeviceBusinessException("DEVICE_ARCHIVED", "Archived devices cannot be reserved.");
        }
        // The device lock above serializes this check with consent revocation.
        if (acquire && "RECYCLING".equals(binding.purpose())) {
            consents.requireGranted(binding);
        }
        int inserted = reservations.insert(binding.reservationId(), binding.deviceId(), binding.purpose(),
                binding.operationId(), binding.requesterId(), binding.serviceSubject(), acquire,
                binding.recipientOrganizationId(), binding.ownershipRevision(),
                binding.providerOrganizationId(), binding.consentId());
        // READ COMMITTED sees the winner after ON CONFLICT waited for its commit.
        var row = reservations.findById(binding.reservationId()).orElseThrow(() ->
                new DeviceBusinessException("DEVICE_RESERVED", "Device is reserved."));
        row.verify(binding);
        if (inserted == 0) row.replay(acquire);
        return new Result(row, acquire && inserted == 1);
    }
}
