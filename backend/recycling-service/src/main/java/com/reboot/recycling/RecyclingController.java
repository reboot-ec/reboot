package com.reboot.recycling;

import com.reboot.common.web.ApiErrors;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/recycling")
class RecyclingController {
    record Version(Long expectedVersion) {}
    record Meta(String requestId) {}
    record Response<T>(T data, Meta meta) {}
    record Summary(UUID id, RecyclingStatus status, long version, String pendingAction) {}
    record Detail(UUID id, UUID deviceId, UUID ownerId, UUID providerOrganizationId, String notes,
                  RecyclingStatus status, long version, String pendingAction) {}

    private final RecyclingService service;
    private final Directory directory;

    RecyclingController(RecyclingService service, Directory directory) {
        this.service = service;
        this.directory = directory;
    }

    private static <T> Response<T> response(T value) {
        return new Response<>(value, new Meta(ApiErrors.requestId()));
    }

    private static URI location(UUID id, UUID organizationId) {
        return URI.create("/api/v1/recycling/" + id
                + (organizationId == null ? "" : "?organizationId=" + organizationId));
    }

    @PostMapping
    ResponseEntity<Response<Summary>> create(@RequestHeader("Idempotency-Key") UUID key,
                                             @RequestBody RecyclingService.CreateRequest request) {
        var created = service.submit(directory.actor(null), key, request);
        RecyclingRequest recycling = created.request();
        Summary summary = new Summary(recycling.id(), recycling.status(), recycling.version(), created.pendingAction());
        return created.pendingAction() == null
                ? ResponseEntity.status(created.fresh() ? 201 : 200).location(location(recycling.id(), null))
                .body(response(summary))
                : ResponseEntity.accepted().location(location(recycling.id(), null)).body(response(summary));
    }

    @GetMapping("/{id}")
    Response<Detail> detail(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId) {
        RecyclingService.Actor actor = directory.actor(organizationId);
        RecyclingRequest request = service.read(actor, id);
        return response(new Detail(request.id(), request.deviceId(), request.ownerId(),
                request.providerOrganizationId(), request.notes(), request.status(), request.version(), null));
    }

    @GetMapping("/{id}/history")
    Response<List<RecyclingHistory>> history(@PathVariable UUID id,
                                             @RequestParam(required = false) UUID organizationId) {
        return response(service.history(directory.actor(organizationId), id));
    }

    private ResponseEntity<Response<Summary>> change(UUID id, UUID key, UUID organizationId, Version body,
                                                       RecyclingService.Action action) {
        if (body == null || body.expectedVersion() == null || body.expectedVersion() < 1) {
            throw new RecyclingService.Failure(RecyclingService.Error.BAD_REQUEST);
        }
        RecyclingService.Actor actor = directory.actor(organizationId);
        var command = new RecyclingService.Command(key, actor, id, action, body.expectedVersion());
        RecyclingRequest result = service.execute(command);
        String pending = service.pendingAction(command);
        Summary summary = new Summary(id, result.status(), result.version(), pending);
        return pending == null ? ResponseEntity.ok(response(summary))
                : ResponseEntity.accepted().location(location(id, organizationId)).body(response(summary));
    }

    @PostMapping("/{id}/accept")
    ResponseEntity<Response<Summary>> accept(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
            @RequestParam(required = false) UUID organizationId, @RequestBody Version body) {
        return change(id, key, organizationId, body, RecyclingService.Action.ACCEPT);
    }

    @PostMapping("/{id}/reject")
    ResponseEntity<Response<Summary>> reject(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
            @RequestParam(required = false) UUID organizationId, @RequestBody Version body) {
        return change(id, key, organizationId, body, RecyclingService.Action.REJECT);
    }

    @PostMapping("/{id}/receive")
    ResponseEntity<Response<Summary>> receive(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
            @RequestParam(required = false) UUID organizationId, @RequestBody Version body) {
        return change(id, key, organizationId, body, RecyclingService.Action.RECEIVE);
    }

    @PostMapping("/{id}/process")
    ResponseEntity<Response<Summary>> process(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
            @RequestParam(required = false) UUID organizationId, @RequestBody Version body) {
        return change(id, key, organizationId, body, RecyclingService.Action.PROCESS);
    }

    @PostMapping("/{id}/complete")
    ResponseEntity<Response<Summary>> complete(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
            @RequestParam(required = false) UUID organizationId, @RequestBody Version body) {
        return change(id, key, organizationId, body, RecyclingService.Action.COMPLETE);
    }

    @PostMapping("/{id}/cancel")
    ResponseEntity<Response<Summary>> cancel(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
            @RequestParam(required = false) UUID organizationId, @RequestBody Version body) {
        return change(id, key, organizationId, body, RecyclingService.Action.CANCEL);
    }
}
