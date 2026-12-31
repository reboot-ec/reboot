package com.reboot.donation;

import com.reboot.common.web.ApiErrors;
import com.reboot.donation.DonationService.Error;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

import static com.reboot.donation.DonationService.*;
import static com.reboot.donation.DonationService.Action.*;
import static com.reboot.donation.DonationQueries.*;

@RestController
@RequestMapping("/api/v1/donations")
@SecurityScheme(name="bearer",type=SecuritySchemeType.HTTP,scheme="bearer",bearerFormat="JWT")
@SecurityRequirement(name="bearer")
class DonationController {
    record Version(Long expectedVersion) {}
    record Meta(String requestId) {}
    record Response<T>(T data, Meta meta) {}

    private final DonationService service;
    private final DonationQueries queries;
    private final Directory directory;

    DonationController(DonationService service,DonationQueries queries,Directory directory) {
        this.service=service;
        this.queries=queries;
        this.directory=directory;
    }

    private static <T> Response<T> response(T value) {
        return new Response<>(value,new Meta(ApiErrors.requestId()));
    }

    private static URI location(UUID id, UUID org) {
        return URI.create("/api/v1/donations/"+id+(org==null ? "" : "?organizationId="+org));
    }

    @PostMapping
    @Operation(summary="Apply for a published donation as an institution writer")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="New request")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Committed replay")
    ResponseEntity<Response<Summary>> create(@RequestHeader("Idempotency-Key") UUID key,
            @RequestParam(required=false) UUID organizationId,@RequestBody Request request) {
        Created created = service.submit(directory.actor(organizationId),key,request);
        Donation d = created.donation();
        return ResponseEntity.status(created.fresh()?201:200).location(location(d.id(),organizationId))
                .body(response(new Summary(d.id(),d.status(),d.version(),null)));
    }

    @GetMapping("/{id}")
    @Operation(summary="Read a case as a recorded party")
    Response<Detail> detail(@PathVariable UUID id,@RequestParam(required=false) UUID organizationId) {
        return response(queries.detail(service.read(directory.actor(organizationId),id)));
    }

    @GetMapping
    @Operation(summary="List permitted cases by descending creation time and ID")
    Response<Page> list(@RequestParam(required=false) UUID organizationId,
            @RequestParam(required=false) Donation.Status status,@RequestParam(defaultValue="10") int limit,
            @RequestParam(required=false) String cursor) {
        Actor actor = directory.actor(organizationId);
        service.authorize(actor,false);
        return response(queries.page(actor,status,limit,cursor));
    }

    private ResponseEntity<Response<Summary>> change(UUID id, UUID key, UUID org, Version body, Action action) {
        if (body.expectedVersion()==null || body.expectedVersion()<1) throw new Failure(Error.VALIDATION_FAILED);
        Donation result = service.execute(new Command(key,directory.actor(org),id,action,body.expectedVersion()));
        boolean pending = (action==ACCEPT && result.status()==Donation.Status.REQUESTED)
                || (action==CONFIRM_RECEIPT && result.status()==Donation.Status.DELIVERED);
        String phase = pending || action==CANCEL ? queries.detail(result).pendingAction() : null;
        var response = response(new Summary(id,result.status(),result.version(),phase));
        return pending ? ResponseEntity.accepted().location(location(id,org)).body(response) : ResponseEntity.ok(response);
    }

    @PostMapping("/{id}/accept")
    @Operation(summary="Accept a donation at its expected version")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Committed or replayed")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="Pending, poll Location")
    ResponseEntity<Response<Summary>> accept(@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key,@RequestParam(required=false) UUID organizationId,
            @RequestBody Version body) {
        return change(id,key,organizationId,body,ACCEPT);
    }

    @PostMapping("/{id}/reject")
    @Operation(summary="Reject a donation at its expected version")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Committed or replayed")
    ResponseEntity<Response<Summary>> reject(@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key,@RequestParam(required=false) UUID organizationId,
            @RequestBody Version body) {
        return change(id,key,organizationId,body,REJECT);
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary="Cancel a donation at its expected version")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Committed or replayed")
    ResponseEntity<Response<Summary>> cancel(@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key,@RequestParam(required=false) UUID organizationId,
            @RequestBody Version body) {
        return change(id,key,organizationId,body,CANCEL);
    }

    @PostMapping("/{id}/deliver")
    @Operation(summary="Record handover of a donation at its expected version")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Committed or replayed")
    ResponseEntity<Response<Summary>> deliver(@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key,@RequestParam(required=false) UUID organizationId,
            @RequestBody Version body) {
        return change(id,key,organizationId,body,DELIVER);
    }

    @PostMapping("/{id}/confirm-receipt")
    @Operation(summary="Confirm institutional receipt and verify the ownership transfer")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Committed or replayed")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="Pending, poll Location")
    ResponseEntity<Response<Summary>> confirmReceipt(@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key,@RequestParam(required=false) UUID organizationId,
            @RequestBody Version body) {
        return change(id,key,organizationId,body,CONFIRM_RECEIPT);
    }
}
