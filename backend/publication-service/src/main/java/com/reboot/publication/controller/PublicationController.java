package com.reboot.publication.controller;

import com.reboot.publication.config.PublicationPrincipal;
import com.reboot.publication.dto.ApiMeta;
import com.reboot.publication.dto.ApiResponse;
import com.reboot.publication.dto.PageResponse;
import com.reboot.publication.dto.PublicationCreateRequest;
import com.reboot.publication.dto.PublicationResponse;
import com.reboot.publication.dto.PublicationUpdateRequest;
import com.reboot.publication.model.PublicationStatus;
import com.reboot.publication.model.PublicationType;
import com.reboot.publication.service.PublicationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@Validated
@RequestMapping("/api/v1/publications")
@Tag(name = "Publications", description = "Publication drafts, public listings and lifecycle")
public class PublicationController {

    private final PublicationService publicationService;

    public PublicationController(PublicationService publicationService) {
        this.publicationService = publicationService;
    }

    @PostMapping
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Create a personal or organization draft")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Draft created"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Authentication is invalid or missing"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Organization membership is insufficient"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Device or publication state conflicts"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "422", description = "Request validation failed"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Authorization dependency is unavailable")
    })
    public ResponseEntity<ApiResponse<PublicationResponse>> create(
            @AuthenticationPrincipal PublicationPrincipal principal,
            @Valid @RequestBody PublicationCreateRequest request) {
        PublicationResponse created = publicationService.create(principal.userId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(success(created));
    }

    @GetMapping
    @Operation(summary = "Browse published listings")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Published page returned"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "A query parameter is malformed"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "422", description = "Pagination or filter bounds are invalid")
    })
    public ApiResponse<PageResponse<PublicationResponse>> listPublic(
            @RequestParam(required = false) PublicationType type,
            @RequestParam(required = false) @jakarta.validation.constraints.Size(max = 64) String category,
            @RequestParam(required = false) @jakarta.validation.constraints.Size(max = 128) String location,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return success(publicationService.listPublic(type, category, location, page, pageSize));
    }

    @GetMapping("/mine")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "List publications owned by the authenticated user")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Owned page returned"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "A query parameter is malformed"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Authentication is invalid or missing"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "422", description = "Pagination bounds are invalid"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Identity verification is unavailable")
    })
    public ApiResponse<PageResponse<PublicationResponse>> listMine(
            @AuthenticationPrincipal PublicationPrincipal principal,
            @RequestParam(required = false) UUID organizationId,
            @RequestParam(required = false) PublicationStatus status,
            @RequestParam(required = false) PublicationType type,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return success(publicationService.listMine(principal.userId(), organizationId, status, type, page, pageSize));
    }

    @GetMapping("/{publicationId}")
    @Operation(summary = "Get a public publication or an owned private draft")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Publication returned"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Publication not found or private"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Organization membership could not be verified")
    })
    public ApiResponse<PublicationResponse> get(
            @Parameter(description = "Publication UUID") @PathVariable UUID publicationId,
            @AuthenticationPrincipal PublicationPrincipal principal) {
        return success(publicationService.get(publicationId, principal == null ? null : principal.userId()));
    }

    @PatchMapping("/{publicationId}")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Edit an owned draft")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Draft updated"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Authentication is invalid or missing"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Organization membership is insufficient"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Publication not found or private"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid state transition or concurrent change"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "422", description = "Request validation failed"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Authorization dependency is unavailable")
    })
    public ApiResponse<PublicationResponse> update(
            @PathVariable UUID publicationId,
            @AuthenticationPrincipal PublicationPrincipal principal,
            @Valid @RequestBody PublicationUpdateRequest request) {
        return success(publicationService.update(publicationId, principal.userId(), request));
    }

    @PostMapping("/{publicationId}/confirm-ai-draft")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Confirm that an AI-generated draft was reviewed by its owner")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Draft confirmed"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Authentication is invalid or missing"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Organization membership is insufficient"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Publication not found or private"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Publication is not an unconfirmed AI draft"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Authorization dependency is unavailable")
    })
    public ApiResponse<PublicationResponse> confirmAiDraft(
            @PathVariable UUID publicationId,
            @AuthenticationPrincipal PublicationPrincipal principal) {
        return success(publicationService.confirmAiDraft(publicationId, principal.userId()));
    }

    @PostMapping("/{publicationId}/publish")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Publish a draft after verifying device eligibility and ownership")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Publication published"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Authentication is invalid or missing"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Ownership or membership is insufficient"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Publication or device not found"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition or device state changed"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Authorization dependency is unavailable")
    })
    public ApiResponse<PublicationResponse> publish(
            @PathVariable UUID publicationId,
            @AuthenticationPrincipal PublicationPrincipal principal) {
        return success(publicationService.publish(publicationId, principal.userId()));
    }

    @PostMapping("/{publicationId}/close")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Withdraw a published listing")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Publication withdrawn"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Authentication is invalid or missing"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Organization membership is insufficient"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Publication not found or private"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid state transition"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Authorization dependency is unavailable")
    })
    public ApiResponse<PublicationResponse> close(
            @PathVariable UUID publicationId,
            @AuthenticationPrincipal PublicationPrincipal principal) {
        return success(publicationService.close(publicationId, principal.userId()));
    }

    @PostMapping("/{publicationId}/cancel")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(summary = "Cancel an owned draft or listing")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Publication cancelled"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Authentication is invalid or missing"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Organization membership is insufficient"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Publication not found or private"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid state transition"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Authorization dependency is unavailable")
    })
    public ApiResponse<PublicationResponse> cancel(
            @PathVariable UUID publicationId,
            @AuthenticationPrincipal PublicationPrincipal principal) {
        return success(publicationService.cancel(publicationId, principal.userId()));
    }

    private <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(data, new ApiMeta(MDC.get("requestId")));
    }
}
