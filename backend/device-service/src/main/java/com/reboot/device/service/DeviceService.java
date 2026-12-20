package com.reboot.device.service;

import com.reboot.device.dto.DeviceConditionUpdateRequest;
import com.reboot.device.dto.DeviceCreateRequest;
import com.reboot.device.dto.DeviceHistoryResponse;
import com.reboot.device.dto.DeviceResponse;
import com.reboot.device.dto.DeviceUpdateRequest;
import com.reboot.device.dto.PageResponse;
import com.reboot.device.model.DeviceCondition;
import com.reboot.device.model.DeviceStatus;

import java.util.UUID;

public interface DeviceService {

    DeviceResponse createDevice(UUID actorUserId, UUID organizationId, DeviceCreateRequest request);

    DeviceResponse verifyPublicationScope(UUID deviceId, UUID actorUserId, UUID organizationId);

    DeviceResponse getDeviceById(UUID deviceId, UUID actorUserId);

    PageResponse<DeviceResponse> listDevices(UUID actorUserId, UUID organizationId, DeviceStatus status,
                                             DeviceCondition condition, int page, int pageSize);

    DeviceResponse updateDevice(UUID deviceId, UUID actorUserId, DeviceUpdateRequest request);

    DeviceResponse updateCondition(UUID deviceId, UUID actorUserId, DeviceConditionUpdateRequest request);

    DeviceResponse archiveDevice(UUID deviceId, UUID actorUserId);

    PageResponse<DeviceHistoryResponse> listHistory(UUID deviceId, UUID actorUserId, int page, int pageSize);
}
