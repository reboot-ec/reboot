package com.reboot.repair;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/repairs")
@SecurityScheme(name="bearer", type=SecuritySchemeType.HTTP, scheme="bearer", bearerFormat="JWT")
@SecurityRequirement(name="bearer")
@ApiResponses({
        @ApiResponse(responseCode="400", description="Malformed body or query",
                content=@Content(schema=@Schema(implementation=Api.Failure.class))),
        @ApiResponse(responseCode="401", description="Invalid credentials",
                content=@Content(schema=@Schema(implementation=Api.Failure.class))),
        @ApiResponse(responseCode="403", description="Forbidden actor or scope",
                content=@Content(schema=@Schema(implementation=Api.Failure.class))),
        @ApiResponse(responseCode="404", description="Repair or device not found",
                content=@Content(schema=@Schema(implementation=Api.Failure.class))),
        @ApiResponse(responseCode="409", description="Version, lifecycle, reservation or idempotency conflict",
                content=@Content(schema=@Schema(implementation=Api.Failure.class))),
        @ApiResponse(responseCode="422", description="Validation failed or ineligible shop",
                content=@Content(schema=@Schema(implementation=Api.Failure.class))),
        @ApiResponse(responseCode="500", description="Internal error",
                content=@Content(schema=@Schema(implementation=Api.Failure.class))),
        @ApiResponse(responseCode="503", description="Verification unavailable or creation pending",
                content=@Content(schema=@Schema(implementation=Api.Failure.class)))
})
class RepairController {
    private final RepairService service;
    private final HttpServletRequest request;

    RepairController(RepairService service, HttpServletRequest request) {
        this.service = service;
        this.request = request;
    }

    private void query(String... allowed) {
        var names = Set.of(allowed);
        request.getParameterMap().forEach((key, values) -> {
            if (!names.contains(key) || values.length != 1 || values[0].isBlank()) throw new RepairException("BAD_REQUEST");
        });
    }

    private int limit(int value) {
        if (value < 1 || value > 20) throw new RepairException("BAD_REQUEST");
        return value;
    }

    @PostMapping
    @Operation(summary="Request repair of a personally owned device")
    @ApiResponse(responseCode="201", description="Created", useReturnTypeSchema=true)
    @ApiResponse(responseCode="200", description="Committed replay", useReturnTypeSchema=true)
    ResponseEntity<Api.Response<Api.Detail>> create(@AuthenticationPrincipal Jwt token,
            @RequestHeader(value="Idempotency-Key", required=false) UUID key, @RequestBody Api.Create input) {
        if (request.getParameterMap().containsKey("organizationId")) throw new RepairException("FORBIDDEN");
        query();
        if (Collections.list(request.getHeaders("Idempotency-Key")).size() > 1) throw new RepairException("BAD_REQUEST");
        var result = service.create(token, key, input);
        return ResponseEntity.status(result.created() ? 201 : 200)
                .location(URI.create("/api/v1/repairs/" + result.detail().id()))
                .body(new Api.Response<>(result.detail()));
    }

    @GetMapping
    @Operation(summary="List repairs in one requester or assigned provider scope")
    Api.Response<Api.Page<Api.Summary>> list(@AuthenticationPrincipal Jwt token, @RequestParam Api.Side side,
            @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) Repair.Status status,
            @RequestParam(defaultValue="10") int limit, @RequestParam(required=false) String cursor) {
        query("side","organizationId","status","limit","cursor");
        return new Api.Response<>(service.list(token, side, organizationId, status, limit(limit), cursor));
    }

    @GetMapping("/{id}")
    @Operation(summary="Read an authorized repair and its quotation")
    Api.Response<Api.Detail> detail(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId) {
        query("organizationId");
        return new Api.Response<>(service.detail(token, id, organizationId));
    }

    @GetMapping("/{id}/history")
    @Operation(summary="Read authorized milestones in ascending version order")
    Api.Response<Api.Page<Api.History>> history(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId, @RequestParam(defaultValue="10") int limit,
            @RequestParam(required=false) String cursor) {
        query("organizationId","limit","cursor");
        return new Api.Response<>(service.history(token, id, organizationId, limit(limit), cursor));
    }

    @PostMapping("/{id}/quote")
    @Operation(summary="Submit the only quotation")
    Api.Response<Api.Detail> quote(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId, @RequestBody Api.Offer command) {
        query("organizationId");
        return new Api.Response<>(service.change(token, id, organizationId, RepairAccess.Action.QUOTE, command));
    }

    @PostMapping("/{id}/accept")
    @Operation(summary="Accept the matching quote")
    Api.Response<Api.Detail> accept(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId, @RequestBody Api.Decision command) {
        query("organizationId");
        return new Api.Response<>(service.change(token, id, organizationId, RepairAccess.Action.ACCEPT, command));
    }

    @PostMapping("/{id}/reject")
    @Operation(summary="Reject the matching quote")
    Api.Response<Api.Detail> reject(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId, @RequestBody Api.Decision command) {
        query("organizationId");
        return new Api.Response<>(service.change(token, id, organizationId, RepairAccess.Action.REJECT, command));
    }

    @PostMapping("/{id}/start")
    @Operation(summary="Start accepted work")
    Api.Response<Api.Detail> start(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId, @RequestBody Api.Version command) {
        query("organizationId");
        return new Api.Response<>(service.change(token, id, organizationId, RepairAccess.Action.START, command));
    }

    @PostMapping("/{id}/complete")
    @Operation(summary="Record completion")
    Api.Response<Api.Detail> complete(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId, @RequestBody Api.Version command) {
        query("organizationId");
        return new Api.Response<>(service.change(token, id, organizationId, RepairAccess.Action.COMPLETE, command));
    }

    @PostMapping("/{id}/confirm")
    @Operation(summary="Confirm completion and close")
    Api.Response<Api.Detail> confirm(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId, @RequestBody Api.Version command) {
        query("organizationId");
        return new Api.Response<>(service.change(token, id, organizationId, RepairAccess.Action.CONFIRM, command));
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary="Cancel before work starts")
    Api.Response<Api.Detail> cancel(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId, @RequestBody Api.Version command) {
        query("organizationId");
        return new Api.Response<>(service.change(token, id, organizationId, RepairAccess.Action.CANCEL, command));
    }
}
