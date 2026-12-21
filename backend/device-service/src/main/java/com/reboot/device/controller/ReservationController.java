package com.reboot.device.controller;

import com.reboot.common.web.ApiErrors;
import com.reboot.device.config.ReservationFilter.Workload;
import com.reboot.device.dto.ApiMeta;
import com.reboot.device.dto.ApiErrorResponse;
import com.reboot.device.dto.ApiResponse;
import com.reboot.device.exception.DeviceApiException;
import com.reboot.device.model.DeviceReservation;
import com.reboot.device.model.DeviceReservation.Binding;
import com.reboot.device.service.DeviceAccessClient;
import com.reboot.device.service.ReservationService;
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

    public ReservationController(ReservationService service) {
        this.service = service;
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiErrorResponse> invalidId() {
        return ResponseEntity.unprocessableEntity().body(new ApiErrorResponse(new ApiErrorResponse.ErrorBody(
                "VALIDATION_FAILED", "Expected UUID identifiers.", java.util.List.of(), ApiErrors.requestId())));
    }

    @RequestMapping(path = "/api/v1/internal/devices/{deviceId}/reservations/{reservationId}",
            method = {RequestMethod.PUT, RequestMethod.GET, RequestMethod.DELETE})
    public ResponseEntity<ApiResponse<DeviceReservation>> reserve(
            @PathVariable UUID deviceId, @PathVariable UUID reservationId,
            @RequestParam(required = false) String purpose, @RequestParam(required = false) UUID operationId,
            @RequestParam(required = false) UUID requesterId, @AuthenticationPrincipal Workload caller,
            HttpServletRequest request) {
        if (caller == null) throw DeviceAccessClient.forbidden();
        if (purpose == null || purpose.isBlank() || operationId == null || requesterId == null
                || request.getParameterMap().values().stream().anyMatch(values -> values.length != 1)) {
            throw new DeviceApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED",
                    "A single purpose, operationId and requesterId are required.");
        }
        if (!"REPAIR".equals(purpose)) throw DeviceAccessClient.forbidden();
        var binding = new Binding(reservationId, deviceId, purpose, operationId, requesterId, caller.subject());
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
