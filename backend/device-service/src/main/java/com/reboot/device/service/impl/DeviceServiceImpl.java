package com.reboot.device.service.impl;

import com.reboot.common.events.EventMetadata;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.reboot.device.dto.DeviceConditionUpdateRequest;
import com.reboot.device.dto.DeviceCreateRequest;
import com.reboot.device.dto.DeviceHistoryResponse;
import com.reboot.device.dto.DeviceResponse;
import com.reboot.device.dto.DeviceUpdateRequest;
import com.reboot.device.dto.PageResponse;
import com.reboot.device.exception.DeviceBusinessException;
import com.reboot.device.exception.DeviceNotFoundException;
import com.reboot.device.model.Device;
import com.reboot.device.model.DeviceChangeType;
import com.reboot.device.model.DeviceCondition;
import com.reboot.device.model.DeviceHistory;
import com.reboot.device.model.DeviceStatus;
import com.reboot.device.repository.DeviceHistoryRepository;
import com.reboot.device.repository.DeviceRepository;
import com.reboot.device.model.OutboxMessage;
import com.reboot.device.repository.OutboxRepository;
import com.reboot.device.service.DeviceAccessClient;
import com.reboot.device.service.DeviceService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Service
public class DeviceServiceImpl implements DeviceService {

    private final DeviceRepository devices;
    private final DeviceHistoryRepository history;
    private final ObjectMapper objectMapper;
    private final OutboxRepository outbox;
    private final DeviceAccessClient access;

    public DeviceServiceImpl(DeviceRepository devices, DeviceHistoryRepository history, ObjectMapper objectMapper,
                             OutboxRepository outbox, DeviceAccessClient access) {
        this.devices = devices;
        this.history = history;
        this.objectMapper = objectMapper;
        this.outbox = outbox;
        this.access = access;
    }

    @Override
    @Transactional
    public DeviceResponse createDevice(UUID actorUserId, UUID organizationId, DeviceCreateRequest request) {
        access.requireScope(actorUserId, organizationId);
        if (organizationId != null) {
            access.requireMembership(organizationId, actorUserId, true);
        }
        Device device = new Device(organizationId == null ? actorUserId : null, organizationId,
                normalize(request.deviceType()));
        device.setBrand(normalizeNullable(request.brand()));
        device.setModel(normalizeNullable(request.model()));
        device.setSerialNumber(normalizeNullable(request.serialNumber()));
        device.setDescription(normalizeNullable(request.description()));
        if (request.condition() != null) {
            device.setCondition(request.condition());
        }

        Device saved = devices.saveAndFlush(device);
        ObjectNode changes = fields("deviceType", "brand", "model", "serialNumber", "description", "condition");
        recordChange(saved, DeviceChangeType.CREATED, actorUserId, changes);
        enqueue(saved, OutboxMessage.DEVICE_REGISTERED, saved.getCreatedAt());
        return toResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public DeviceResponse verifyPublicationScope(UUID deviceId, UUID actorUserId, UUID organizationId) {
        Device device = findAuthorizedDevice(deviceId, actorUserId, true);
        if (!java.util.Objects.equals(organizationId, device.getOwnerOrganizationId())) {
            throw DeviceAccessClient.forbidden();
        }
        return toResponse(device);
    }

    @Override
    @Transactional(readOnly = true)
    public DeviceResponse getDeviceById(UUID deviceId, UUID actorUserId) {
        return toResponse(findAuthorizedDevice(deviceId, actorUserId, false));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<DeviceResponse> listDevices(UUID actorUserId, UUID organizationId, DeviceStatus status,
                                                    DeviceCondition condition, int page, int pageSize) {
        DeviceStatus selectedStatus = status == null ? DeviceStatus.ACTIVE : status;
        PageRequest pagination = PageRequest.of(page, pageSize);
        access.requireScope(actorUserId, organizationId);
        if (organizationId == null) {
            return mapPage(devices.findPersonalDevices(actorUserId, selectedStatus, condition, pagination),
                    DeviceServiceImpl::toResponse);
        }
        access.requireMembership(organizationId, actorUserId, false);
        Page<Device> result = devices.findOrganizationDevices(organizationId, selectedStatus, condition, pagination);
        return mapPage(result, DeviceServiceImpl::toResponse);
    }

    @Override
    @Transactional
    public DeviceResponse updateDevice(UUID deviceId, UUID actorUserId, DeviceUpdateRequest request) {
        Device device = findAuthorizedDevice(deviceId, actorUserId, true);
        if (request.deviceType() == null && request.brand() == null && request.model() == null
                && request.serialNumber() == null && request.description() == null) {
            throw new DeviceBusinessException("EMPTY_UPDATE", "At least one device field must be provided.");
        }

        requireActive(device);
        ArrayNode changed = objectMapper.createArrayNode();
        updateText(request.deviceType(), device.getDeviceType(), "deviceType", device::setDeviceType, changed);
        updateText(request.brand(), device.getBrand(), "brand", device::setBrand, changed);
        updateText(request.model(), device.getModel(), "model", device::setModel, changed);
        updateText(request.serialNumber(), device.getSerialNumber(), "serialNumber", device::setSerialNumber, changed);
        updateText(request.description(), device.getDescription(), "description", device::setDescription, changed);

        if (!changed.isEmpty()) {
            Device saved = devices.saveAndFlush(device);
            ObjectNode changes = objectMapper.createObjectNode();
            changes.set("fields", changed);
            recordChange(saved, DeviceChangeType.DETAILS_UPDATED, actorUserId, changes);
            device = saved;
        }
        return toResponse(device);
    }

    @Override
    @Transactional
    public DeviceResponse updateCondition(UUID deviceId, UUID actorUserId,
                                          DeviceConditionUpdateRequest request) {
        Device device = findAuthorizedDevice(deviceId, actorUserId, true);
        requireActive(device);
        DeviceCondition previous = device.getCondition();
        if (previous != request.condition()) {
            device.setCondition(request.condition());
            Device saved = devices.saveAndFlush(device);
            ObjectNode changes = fields("condition");
            changes.put("previous", previous.name());
            changes.put("current", request.condition().name());
            recordChange(saved, DeviceChangeType.CONDITION_CHANGED, actorUserId, changes);
            enqueue(saved, "device.condition-updated.v1", saved.getUpdatedAt());
            device = saved;
        }
        return toResponse(device);
    }

    @Override
    @Transactional
    public DeviceResponse archiveDevice(UUID deviceId, UUID actorUserId) {
        Device device = devices.lockById(deviceId).orElseThrow(DeviceNotFoundException::new);
        authorize(device, actorUserId, true);
        requireActive(device);
        if (devices.reserved(deviceId)) {
            throw new DeviceBusinessException("DEVICE_RESERVED", "Device is reserved.");
        }
        device.setStatus(DeviceStatus.ARCHIVED);
        Device saved = devices.saveAndFlush(device);
        ObjectNode changes = fields("status");
        changes.put("previous", DeviceStatus.ACTIVE.name());
        changes.put("current", DeviceStatus.ARCHIVED.name());
        recordChange(saved, DeviceChangeType.STATUS_CHANGED, actorUserId, changes);
        enqueue(saved, "device.archived.v1", saved.getUpdatedAt());
        return toResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<DeviceHistoryResponse> listHistory(UUID deviceId, UUID actorUserId, int page, int pageSize) {
        Device device = findAuthorizedDevice(deviceId, actorUserId, false);
        PageRequest pagination = PageRequest.of(page, pageSize);
        Page<DeviceHistory> entries = device.getOwnerOrganizationId() == null
                ? history.findPersonalHistory(deviceId, actorUserId, pagination)
                : history.findOrganizationHistory(deviceId, device.getOwnerOrganizationId(), pagination);
        return mapPage(entries, entry -> new DeviceHistoryResponse(
                entry.getId().getDeviceId(),
                entry.getId().getDeviceVersion(),
                entry.getChangeType(),
                entry.getActorUserId(),
                entry.getChangedFields(),
                entry.getOccurredAt()));
    }

    private Device findAuthorizedDevice(UUID deviceId, UUID actorUserId, boolean write) {
        Device device = devices.findById(deviceId).orElseThrow(DeviceNotFoundException::new);
        authorize(device, actorUserId, write);
        return device;
    }

    private void authorize(Device device, UUID actorUserId, boolean write) {
        access.requireScope(actorUserId, device.getOwnerOrganizationId());
        if (device.getOwnerOrganizationId() != null) {
            access.requireMembership(device.getOwnerOrganizationId(), actorUserId, write);
        } else if (!actorUserId.equals(device.getOwnerUserId())) {
            throw DeviceAccessClient.forbidden();
        }
    }

    private void enqueue(Device device, String topic, OffsetDateTime occurredAt) {
        UUID eventId = UUID.randomUUID();
        ObjectNode event = objectMapper.createObjectNode();
        EventMetadata.write(event, eventId, topic, occurredAt);
        var data = event.putObject("data").put("deviceId", device.getId().toString());
        if (!OutboxMessage.DEVICE_REGISTERED.equals(topic)) {
            data.put("deviceVersion", device.getVersion());
        }
        outbox.insert(new OutboxMessage(eventId, device.getId(), topic,
                event.toString(), 0), occurredAt);
    }

    private void requireActive(Device device) {
        if (device.getStatus() != DeviceStatus.ACTIVE) {
            throw new DeviceBusinessException("DEVICE_ARCHIVED", "Archived devices cannot be modified.");
        }
    }

    private void recordChange(Device device, DeviceChangeType type, UUID actorUserId, ObjectNode changedFields) {
        history.saveAndFlush(new DeviceHistory(device, type, actorUserId, changedFields,
                OffsetDateTime.now(ZoneOffset.UTC)));
    }

    private ObjectNode fields(String... names) {
        ObjectNode changes = objectMapper.createObjectNode();
        ArrayNode fields = changes.putArray("fields");
        for (String name : names) {
            fields.add(name);
        }
        return changes;
    }

    private void updateText(String requested, String existing, String field,
                            java.util.function.Consumer<String> setter, ArrayNode changed) {
        if (requested == null) {
            return;
        }
        String normalized = normalize(requested);
        if (!normalized.equals(existing)) {
            setter.accept(normalized);
            changed.add(field);
        }
    }

    private static String normalize(String value) {
        return value.trim();
    }

    private static String normalizeNullable(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static DeviceResponse toResponse(Device device) {
        return new DeviceResponse(device.getId(), device.getDeviceType(), device.getBrand(), device.getModel(),
                device.getDescription(), device.getCondition(), device.getStatus(), device.getVersion(),
                device.getOwnershipRevision(), device.getCreatedAt(), device.getUpdatedAt());
    }

    private <T, R> PageResponse<R> mapPage(Page<T> page, java.util.function.Function<T, R> mapper) {
        List<R> items = page.getContent().stream().map(mapper).toList();
        return new PageResponse<>(items, page.getNumber(), page.getSize(), page.getTotalElements(),
                page.getTotalPages());
    }
}
