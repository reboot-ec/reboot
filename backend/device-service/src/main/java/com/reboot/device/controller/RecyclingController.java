package com.reboot.device.controller;

import com.reboot.common.web.ApiErrors;
import com.reboot.device.config.ReservationFilter.Workload;
import com.reboot.device.dto.ApiMeta;
import com.reboot.device.dto.ApiResponse;
import com.reboot.device.exception.DeviceApiException;
import com.reboot.device.service.DeviceAccessClient;
import com.reboot.device.service.RecyclingService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import jakarta.servlet.http.HttpServletRequest;

import java.util.UUID;

@RestController
public class RecyclingController {
    private final RecyclingService service;
    public RecyclingController(RecyclingService service) { this.service = service; }
    private <T> ApiResponse<T> ok(T value) { return new ApiResponse<>(value, new ApiMeta(ApiErrors.requestId())); }

    @GetMapping("/api/v1/internal/devices/{deviceId}/recycling-eligibility")
    public ApiResponse<?> eligibility(@PathVariable UUID deviceId, @RequestParam UUID ownerUserId,
                                      @RequestParam long ownershipRevision, @AuthenticationPrincipal Workload caller) {
        require(caller, "device:eligibility:recycling");
        return ok(service.recyclingEligibility(deviceId, ownerUserId, ownershipRevision));
    }

    @RequestMapping(path = "/api/v1/internal/devices/{deviceId}/recycling-reservations/{reservationId}",
            method = {RequestMethod.GET, RequestMethod.PUT, RequestMethod.DELETE})
    public ApiResponse<?> consent(@PathVariable UUID deviceId, @PathVariable UUID reservationId,
                                  @RequestParam UUID operationId, @RequestParam UUID ownerUserId,
                                  @RequestParam long ownershipRevision, @RequestParam String purpose,
                                  HttpServletRequest request, @AuthenticationPrincipal Workload caller) {
        require(caller, "GET".equals(request.getMethod()) ? "device:eligibility:recycling" : "device:reserve:recycling");
        if (!"RECYCLING".equals(purpose)) throw new DeviceApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "Purpose must be RECYCLING.");
        var b = new RecyclingService.Binding(deviceId, reservationId, operationId, ownerUserId, ownershipRevision);
        return ok("GET".equals(request.getMethod()) ? service.readConsent(b) : service.consent(b, "PUT".equals(request.getMethod())));
    }

    @PutMapping("/api/v1/internal/devices/{deviceId}/recycling-completions/{completionId}")
    public ApiResponse<?> complete(@PathVariable UUID deviceId, @PathVariable UUID completionId,
                                   @RequestParam UUID reservationId, @RequestParam UUID operationId,
                                   @RequestParam UUID ownerUserId, @RequestParam long ownershipRevision,
                                   @RequestParam UUID coordinationId, @AuthenticationPrincipal Workload caller) {
        require(caller, "device:complete:recycling");
        return ok(service.complete(completionId, deviceId,
                new RecyclingService.Binding(deviceId, reservationId, operationId, ownerUserId, ownershipRevision), coordinationId));
    }

    private static void require(Workload caller, String scope) {
        if (caller == null || !scope.equals(caller.scope())) throw DeviceAccessClient.forbidden();
    }
}
