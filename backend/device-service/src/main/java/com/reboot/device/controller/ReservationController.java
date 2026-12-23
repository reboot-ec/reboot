package com.reboot.device.controller;

import com.reboot.common.web.ApiErrors;
import com.reboot.device.config.ReservationFilter.Workload;
import com.reboot.device.dto.ApiMeta;
import com.reboot.device.dto.ApiErrorResponse;
import com.reboot.device.dto.ApiResponse;
import com.reboot.device.exception.DeviceApiException;
import com.reboot.device.model.DeviceReservation.Binding;
import com.reboot.device.service.DeviceAccessClient;
import com.reboot.device.service.ReservationService;
import com.reboot.device.service.DonationTransferService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.UUID;

@Hidden
@RestController
public class ReservationController {
    private final ReservationService service;

    private final DonationTransferService transfers;

    public ReservationController(ReservationService service, DonationTransferService transfers) {
        this.transfers = transfers;
        this.service = service;
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiErrorResponse> invalidId() {
        return ResponseEntity.unprocessableEntity().body(new ApiErrorResponse(new ApiErrorResponse.ErrorBody(
                "VALIDATION_FAILED", "Expected UUID identifiers.", java.util.List.of(), ApiErrors.requestId())));
    }

    @GetMapping("/api/v1/internal/devices/{deviceId}/donation-eligibility")
    public ApiResponse<DonationTransferService.Snapshot> eligibility(@PathVariable UUID deviceId,
            @RequestParam(required = false) UUID reservationId, @RequestParam(required = false) UUID operationId,
            @AuthenticationPrincipal Workload caller) {
        if (caller == null || !"device:eligibility:donation".equals(caller.scope())) throw DeviceAccessClient.forbidden();
        return new ApiResponse<>(transfers.snapshot(deviceId, reservationId, operationId), new ApiMeta(ApiErrors.requestId()));
    }

    @RequestMapping(path = {"/api/v1/internal/devices/{deviceId}/reservations/{reservationId}",
            "/api/v1/internal/devices/{deviceId}/reservations/{reservationId}/transfers/{transferId}"},
            method = {RequestMethod.PUT, RequestMethod.GET, RequestMethod.DELETE})
    public ResponseEntity<?> reserve(
            @PathVariable UUID deviceId, @PathVariable UUID reservationId,
            @RequestParam(required = false) String purpose, @RequestParam(required = false) UUID operationId,
            @RequestParam(required = false) UUID requesterId, @AuthenticationPrincipal Workload caller,
            @PathVariable(required = false) UUID transferId,
            @RequestParam(required = false) UUID recipientOrganizationId,
            @RequestParam(required = false) Long ownershipRevision,
            org.springframework.security.core.Authentication authentication, HttpServletRequest request) {
        if (caller == null) throw DeviceAccessClient.forbidden();
        if (purpose == null || purpose.isBlank() || operationId == null || requesterId == null
                || request.getParameterMap().values().stream().anyMatch(values -> values.length != 1)) {
            throw new DeviceApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED",
                    "A single purpose, operationId and requesterId are required.");
        }
        boolean donation = "DONATION".equals(purpose);
        String scope = transferId != null ? "device:transfer:donation"
                : donation ? "device:reserve:donation" : "device:reserve:repair";
        if (!scope.equals(caller.scope()) || (!donation && (transferId != null || !"REPAIR".equals(purpose)))) {
            throw DeviceAccessClient.forbidden();
        }
        if (donation && request.getParameterMap().size() != 5) {
            throw new DeviceApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "Unexpected binding.");
        }
        if (donation ? recipientOrganizationId == null || ownershipRevision == null || ownershipRevision < 1
                : recipientOrganizationId != null || ownershipRevision != null) {
            throw new DeviceApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "Invalid binding.");
        }
        var binding = new Binding(reservationId, deviceId, purpose, operationId, requesterId, caller.subject(),
                recipientOrganizationId, ownershipRevision);
        if (transferId != null) {
            if ("DELETE".equals(request.getMethod())) return ResponseEntity.status(405).build();
            var transfer = transfers.transfer(binding, transferId, "PUT".equals(request.getMethod()),
                    caller.requester(), (String) authentication.getCredentials());
            return ResponseEntity.status(transfer.created() ? 201 : 200)
                    .body(new ApiResponse<>(transfer.proof(), new ApiMeta(ApiErrors.requestId())));
        }
        var result = switch (request.getMethod()) {
            case "PUT" -> {
                if (!requesterId.equals(caller.requester())) throw DeviceAccessClient.forbidden();
                yield service.write(binding, true);
            }
            case "GET" -> service.read(binding);
            case "DELETE" -> service.write(binding, false);
            default -> throw DeviceAccessClient.forbidden();
        };
        return ResponseEntity.status(result.created() ? 201 : 200)
                .body(new ApiResponse<>(result.reservation(), new ApiMeta(ApiErrors.requestId())));
    }
}
