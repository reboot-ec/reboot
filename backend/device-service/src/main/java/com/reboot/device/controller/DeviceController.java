package com.reboot.device.controller;

import com.reboot.device.config.DevicePrincipal;
import com.reboot.device.dto.ApiMeta;
import com.reboot.device.dto.DeviceConditionUpdateRequest;
import com.reboot.device.dto.DeviceCreateRequest;
import com.reboot.device.dto.DeviceHistoryResponse;
import com.reboot.device.dto.DeviceResponse;
import com.reboot.device.dto.DeviceUpdateRequest;
import com.reboot.device.dto.PageResponse;
import com.reboot.device.model.DeviceCondition;
import com.reboot.device.model.DeviceStatus;
import com.reboot.device.service.DeviceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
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
@RequestMapping("/api/v1/devices")
@Tag(name = "Devices", description = "Authenticated device registry and lifecycle")
@SecurityRequirement(name = "bearerAuth")
public class DeviceController {

    private final DeviceService deviceService;

    public DeviceController(DeviceService deviceService) {
        this.deviceService = deviceService;
    }

    @PostMapping
    @Operation(summary = "Register a personal or organization device")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Device registered"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Device scope or operation is forbidden"),
            @ApiResponse(responseCode = "503", description = "Access verification unavailable"),
            @ApiResponse(responseCode = "422", description = "Validation failed")
    })
    public ResponseEntity<com.reboot.device.dto.ApiResponse<DeviceResponse>> createDevice(
            @AuthenticationPrincipal DevicePrincipal principal,
            @RequestParam(required = false) UUID organizationId,
            @Valid @RequestBody DeviceCreateRequest request) {
        DeviceResponse created = deviceService.createDevice(principal.userId(), organizationId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(success(created));
    }

    @GetMapping("/{deviceId}/publication-access")
    @Operation(summary = "Verify device write access in the exact ownership scope")
    public com.reboot.device.dto.ApiResponse<DeviceResponse> publicationAccess(
            @PathVariable UUID deviceId, @AuthenticationPrincipal DevicePrincipal principal,
            @RequestParam(required = false) UUID organizationId) {
        return success(deviceService.verifyPublicationScope(deviceId, principal.userId(), organizationId));
    }

    @GetMapping("/{deviceId}")
    @Operation(summary = "Get a device owned by the authenticated user")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Device returned"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Device scope or operation is forbidden"),
            @ApiResponse(responseCode = "503", description = "Access verification unavailable"),
            @ApiResponse(responseCode = "404", description = "Device not found")
    })
    public com.reboot.device.dto.ApiResponse<DeviceResponse> getDevice(
            @Parameter(description = "Device UUID") @PathVariable UUID deviceId,
            @AuthenticationPrincipal DevicePrincipal principal) {
        return success(deviceService.getDeviceById(deviceId, principal.userId()));
    }

    @GetMapping
    @Operation(summary = "List personal devices or devices of an authorized organization")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Page of devices returned"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Device scope or operation is forbidden"),
            @ApiResponse(responseCode = "503", description = "Access verification unavailable"),
            @ApiResponse(responseCode = "400", description = "Invalid query parameter type"),
            @ApiResponse(responseCode = "422", description = "Page bounds are invalid")
    })
    public com.reboot.device.dto.ApiResponse<PageResponse<DeviceResponse>> listDevices(
            @AuthenticationPrincipal DevicePrincipal principal,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
            @RequestParam(required = false) UUID organizationId,
            @RequestParam(required = false) DeviceStatus status,
            @RequestParam(required = false) DeviceCondition condition) {
        return success(deviceService.listDevices(principal.userId(), organizationId, status, condition, page, pageSize));
    }

    @PatchMapping("/{deviceId}")
    @Operation(summary = "Update details of an active device")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Device updated"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Device scope or operation is forbidden"),
            @ApiResponse(responseCode = "503", description = "Access verification unavailable"),
            @ApiResponse(responseCode = "404", description = "Device not found"),
            @ApiResponse(responseCode = "409", description = "Device is archived or update is empty"),
            @ApiResponse(responseCode = "422", description = "Validation failed")
    })
    public com.reboot.device.dto.ApiResponse<DeviceResponse> updateDevice(
            @Parameter(description = "Device UUID") @PathVariable UUID deviceId,
            @AuthenticationPrincipal DevicePrincipal principal,
            @Valid @RequestBody DeviceUpdateRequest request) {
        return success(deviceService.updateDevice(deviceId, principal.userId(), request));
    }

    @PatchMapping("/{deviceId}/condition")
    @Operation(summary = "Update the condition of an active device")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Condition updated"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Device scope or operation is forbidden"),
            @ApiResponse(responseCode = "503", description = "Access verification unavailable"),
            @ApiResponse(responseCode = "404", description = "Device not found"),
            @ApiResponse(responseCode = "409", description = "Device is archived"),
            @ApiResponse(responseCode = "422", description = "Validation failed")
    })
    public com.reboot.device.dto.ApiResponse<DeviceResponse> updateCondition(
            @Parameter(description = "Device UUID") @PathVariable UUID deviceId,
            @AuthenticationPrincipal DevicePrincipal principal,
            @Valid @RequestBody DeviceConditionUpdateRequest request) {
        return success(deviceService.updateCondition(deviceId, principal.userId(), request));
    }

    @PostMapping("/{deviceId}/archive")
    @Operation(summary = "Archive an active device")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Device archived"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Device scope or operation is forbidden"),
            @ApiResponse(responseCode = "503", description = "Access verification unavailable"),
            @ApiResponse(responseCode = "404", description = "Device not found"),
            @ApiResponse(responseCode = "409", description = "Device is already archived")
    })
    public com.reboot.device.dto.ApiResponse<DeviceResponse> archiveDevice(
            @Parameter(description = "Device UUID") @PathVariable UUID deviceId,
            @AuthenticationPrincipal DevicePrincipal principal) {
        return success(deviceService.archiveDevice(deviceId, principal.userId()));
    }

    @GetMapping("/{deviceId}/history")
    @Operation(summary = "List the history of a device owned by the authenticated user")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Page of device history returned"),
            @ApiResponse(responseCode = "401", description = "Authentication required"),
            @ApiResponse(responseCode = "403", description = "Device scope or operation is forbidden"),
            @ApiResponse(responseCode = "503", description = "Access verification unavailable"),
            @ApiResponse(responseCode = "404", description = "Device not found")
    })
    public com.reboot.device.dto.ApiResponse<PageResponse<DeviceHistoryResponse>> listHistory(
            @Parameter(description = "Device UUID") @PathVariable UUID deviceId,
            @AuthenticationPrincipal DevicePrincipal principal,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return success(deviceService.listHistory(deviceId, principal.userId(), page, pageSize));
    }

    private <T> com.reboot.device.dto.ApiResponse<T> success(T data) {
        return new com.reboot.device.dto.ApiResponse<>(data, new ApiMeta(MDC.get("requestId")));
    }
}
