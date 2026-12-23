package com.reboot.publication.controller;

import com.reboot.common.web.ApiErrors;
import com.reboot.publication.dto.ApiMeta;
import com.reboot.publication.dto.ApiResponse;
import com.reboot.publication.exception.PublicationApiException;
import com.reboot.publication.service.impl.DonationHoldService;
import com.reboot.publication.service.impl.DonationHoldService.Binding;
import com.reboot.publication.service.impl.DonationHoldService.Command;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@Hidden
@RestController
@RequestMapping("/api/v1/internal/publications/{publicationId}")
public class DonationController {
    private final DonationHoldService service;

    public DonationController(DonationHoldService service) {
        this.service = service;
    }

    @GetMapping("/donation-eligibility")
    public ApiResponse<DonationHoldService.Eligibility> eligibility(@PathVariable UUID publicationId) {
        return new ApiResponse<>(service.eligibility(publicationId), new ApiMeta(ApiErrors.requestId()));
    }

    @RequestMapping(path = {"/donation-holds/{attemptId}", "/donation-holds/{attemptId}/closure"},
            method = {RequestMethod.GET, RequestMethod.PUT, RequestMethod.DELETE})
    public ApiResponse<DonationHoldService.Proof> hold(@PathVariable UUID publicationId, @PathVariable UUID attemptId,
            @RequestParam(required = false) UUID deviceId, @RequestParam(required = false) UUID donorId,
            @RequestParam(required = false) UUID reservationId, @RequestParam(required = false) Long ownershipRevision,
            @RequestParam(required = false) Long listingVersion, HttpServletRequest request) {
        if (deviceId == null || donorId == null || reservationId == null || ownershipRevision == null
                || ownershipRevision < 1 || listingVersion == null || listingVersion < 0
                || request.getParameterMap().size() != 5
                || request.getParameterMap().values().stream().anyMatch(values -> values.length != 1)) {
            throw new PublicationApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "Invalid binding.");
        }
        boolean closure = request.getRequestURI().endsWith("/closure");
        Command command = switch (request.getMethod()) {
            case "GET" -> closure ? Command.READ_CLOSURE : Command.READ;
            case "PUT" -> closure ? Command.CLOSE : Command.ACQUIRE;
            case "DELETE" -> {
                if (closure) throw new PublicationApiException(HttpStatus.METHOD_NOT_ALLOWED,
                        "METHOD_NOT_ALLOWED", "Closure is permanent.");
                yield Command.RELEASE;
            }
            default -> throw new IllegalStateException();
        };
        var binding = new Binding(attemptId, publicationId, deviceId, donorId, ownershipRevision,
                listingVersion, reservationId);
        return new ApiResponse<>(service.apply(binding, command), new ApiMeta(ApiErrors.requestId()));
    }
}
