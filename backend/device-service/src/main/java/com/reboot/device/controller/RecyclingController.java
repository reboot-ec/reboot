package com.reboot.device.controller;

import com.reboot.common.web.ApiErrors;
import com.reboot.device.config.ReservationFilter.Workload;
import com.reboot.device.dto.ApiMeta;
import com.reboot.device.dto.ApiResponse;
import com.reboot.device.exception.DeviceApiException;
import com.reboot.device.model.DeviceReservation.Binding;
import com.reboot.device.service.DeviceAccessClient;
import com.reboot.device.service.RecyclingConsentService;
import com.reboot.device.service.ReservationService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Set;
import java.util.UUID;

@Hidden
@RestController
@RequestMapping("/api/v1/internal/devices/{deviceId}")
public class RecyclingController {
    private static final Set<String> CONSENT_PARAMETERS = Set.of("operationId", "requesterId",
            "providerOrganizationId", "ownershipRevision", "reservationId");
    private static final Set<String> RESERVATION_PARAMETERS = Set.of("purpose", "operationId", "requesterId",
            "providerOrganizationId", "ownershipRevision", "consentId");

    private final ReservationService reservations;
    private final RecyclingConsentService consents;
    private final String recyclingSubject;

    public RecyclingController(ReservationService reservations, RecyclingConsentService consents,
                               @Value("${reservation.recycling.subject:}") String recyclingSubject) {
        this.reservations = reservations;
        this.consents = consents;
        this.recyclingSubject = recyclingSubject;
    }

    @GetMapping("/eligibility/recycling")
    public ApiResponse<RecyclingConsentService.Eligibility> eligibility(@PathVariable UUID deviceId,
            @AuthenticationPrincipal Workload caller) {
        require(caller, "device:eligibility:recycling");
        return body(consents.eligibility(deviceId));
    }

    @RequestMapping(path = "/recycling-consents/{consentId}",
            method = {RequestMethod.PUT, RequestMethod.GET, RequestMethod.DELETE})
    public ResponseEntity<?> consent(@PathVariable UUID deviceId, @PathVariable UUID consentId,
            @RequestParam(required = false) UUID operationId, @RequestParam(required = false) UUID requesterId,
            @RequestParam(required = false) UUID providerOrganizationId,
            @RequestParam(required = false) Long ownershipRevision,
            @RequestParam(required = false) UUID reservationId,
            @AuthenticationPrincipal Workload caller, HttpServletRequest request) {
        require(caller, "device:consent:recycling");
        validate(request, CONSENT_PARAMETERS, ownershipRevision);
        var binding = binding(reservationId, deviceId, operationId, requesterId, providerOrganizationId,
                ownershipRevision, consentId);
        return switch (request.getMethod()) {
            case "PUT" -> {
                if (!requesterId.equals(caller.requester())) throw DeviceAccessClient.forbidden();
                var result = consents.register(binding);
                yield ResponseEntity.status(result.created() ? 201 : 200).body(body(result.proof()));
            }
            case "GET" -> ResponseEntity.ok(body(consents.read(binding)));
            case "DELETE" -> ResponseEntity.ok(body(consents.revoke(binding)));
            default -> throw DeviceAccessClient.forbidden();
        };
    }

    @RequestMapping(path = "/reservations/{reservationId}", params = "purpose=RECYCLING",
            method = {RequestMethod.PUT, RequestMethod.GET, RequestMethod.DELETE})
    public ResponseEntity<?> reserve(@PathVariable UUID deviceId, @PathVariable UUID reservationId,
            @RequestParam(required = false) UUID operationId, @RequestParam(required = false) UUID requesterId,
            @RequestParam(required = false) UUID providerOrganizationId,
            @RequestParam(required = false) Long ownershipRevision,
            @RequestParam(required = false) UUID consentId,
            @AuthenticationPrincipal Workload caller, HttpServletRequest request) {
        require(caller, "device:reserve:recycling");
        validate(request, RESERVATION_PARAMETERS, ownershipRevision);
        var binding = binding(reservationId, deviceId, operationId, requesterId, providerOrganizationId,
                ownershipRevision, consentId);
        var result = switch (request.getMethod()) {
            case "PUT" -> reservations.write(binding, true);
            case "GET" -> reservations.read(binding);
            case "DELETE" -> reservations.write(binding, false);
            default -> throw DeviceAccessClient.forbidden();
        };
        return ResponseEntity.status(result.created() ? 201 : 200).body(body(result.reservation()));
    }

    // The stored subject is always the Recycling actor, including when Publication only reads.
    private Binding binding(UUID reservationId, UUID deviceId, UUID operationId, UUID requesterId,
                            UUID providerOrganizationId, Long ownershipRevision, UUID consentId) {
        return new Binding(reservationId, deviceId, "RECYCLING", operationId, requesterId, recyclingSubject,
                null, ownershipRevision, providerOrganizationId, consentId);
    }

    private static void require(Workload caller, String scope) {
        if (caller == null || !scope.equals(caller.scope())) throw DeviceAccessClient.forbidden();
    }

    private static void validate(HttpServletRequest request, Set<String> expected, Long ownershipRevision) {
        var parameters = request.getParameterMap();
        if (!parameters.keySet().equals(expected)
                || parameters.values().stream().anyMatch(values -> values.length != 1 || values[0].isBlank())
                || ownershipRevision == null || ownershipRevision < 1) {
            throw new DeviceApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Invalid binding.");
        }
    }

    private static <T> ApiResponse<T> body(T data) {
        return new ApiResponse<>(data, new ApiMeta(ApiErrors.requestId()));
    }
}
