package com.reboot.publication.controller;

import com.reboot.common.web.ApiErrors;
import com.reboot.publication.config.RecyclingFilter;
import com.reboot.publication.dto.ApiMeta;
import com.reboot.publication.dto.ApiResponse;
import com.reboot.publication.exception.PublicationApiException;
import com.reboot.publication.service.impl.RecyclingHoldService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/internal/publications")
public class RecyclingController {
    private final RecyclingHoldService service;
    public RecyclingController(RecyclingHoldService service) { this.service = service; }

    @GetMapping("/{publicationId}/recycling-eligibility")
    public ApiResponse<RecyclingHoldService.Eligibility> eligibility(@PathVariable UUID publicationId,
            @AuthenticationPrincipal RecyclingFilter.Workload caller) {
        require(caller, "publication:eligibility:recycling");
        return ok(service.eligibility(publicationId));
    }

    @RequestMapping(path = {"/{publicationId}/recycling-holds/{coordinationId}", "/{publicationId}/recycling-holds/{coordinationId}/closure"},
            method = {RequestMethod.GET, RequestMethod.PUT, RequestMethod.DELETE})
    public ApiResponse<RecyclingHoldService.Proof> hold(@PathVariable UUID publicationId,
            @PathVariable UUID coordinationId, @RequestParam UUID deviceId, @RequestParam UUID operationId,
            @RequestParam UUID ownerUserId, @RequestParam long ownershipRevision, @RequestParam UUID reservationId,
            @RequestParam long listingVersion, @RequestParam Instant consentAt, HttpServletRequest request,
            @AuthenticationPrincipal RecyclingFilter.Workload caller) {
        String scope = request.getMethod().equals("GET") ? "publication:hold:recycling"
                : request.getRequestURI().endsWith("/closure") ? "publication:close:recycling" : "publication:hold:recycling";
        require(caller, scope);
        if (request.getRequestURI().endsWith("/closure") && !request.getMethod().equals("PUT")) {
            if (!request.getMethod().equals("GET")) throw new PublicationApiException(org.springframework.http.HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "Closure is permanent.");
        }
        var binding = new RecyclingHoldService.Binding(coordinationId, publicationId, deviceId, operationId,
                ownerUserId, ownershipRevision, reservationId, listingVersion, consentAt);
        if (request.getRequestURI().endsWith("/closure")) {
            return ok(service.apply(binding, request.getMethod().equals("GET")
                    ? RecyclingHoldService.Command.READ_CLOSURE : RecyclingHoldService.Command.CLOSE));
        }
        return ok(switch (request.getMethod()) {
            case "GET" -> service.apply(binding, RecyclingHoldService.Command.READ);
            case "PUT" -> service.acquire(binding);
            case "DELETE" -> service.apply(binding, RecyclingHoldService.Command.RELEASE);
            default -> throw new IllegalStateException();
        });
    }

    @GetMapping("/devices/{deviceId}/recycling-holds/{coordinationId}/closure")
    public RecyclingHoldService.Proof closure(@PathVariable UUID deviceId,
            @PathVariable UUID coordinationId, @RequestParam UUID operationId, @RequestParam UUID ownerUserId,
            @RequestParam long ownershipRevision, @RequestParam UUID reservationId,
            @AuthenticationPrincipal RecyclingFilter.Workload caller) {
        require(caller, "publication:close:recycling");
        var binding = new RecyclingHoldService.Binding(coordinationId, null, deviceId, operationId, ownerUserId,
                ownershipRevision, reservationId, 0, null);
        return service.closure(binding);
    }

    private <T> ApiResponse<T> ok(T value) { return new ApiResponse<>(value, new ApiMeta(ApiErrors.requestId())); }
    private static void require(RecyclingFilter.Workload caller, String scope) {
        if (caller == null || !scope.equals(caller.scope())) throw new PublicationApiException(org.springframework.http.HttpStatus.FORBIDDEN, "FORBIDDEN", "Access is forbidden.");
    }
}
