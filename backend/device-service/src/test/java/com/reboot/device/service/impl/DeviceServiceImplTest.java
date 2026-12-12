package com.reboot.device.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reboot.device.dto.DeviceCreateRequest;
import com.reboot.device.dto.DeviceResponse;
import com.reboot.device.dto.DeviceUpdateRequest;
import com.reboot.device.exception.DeviceBusinessException;
import com.reboot.device.exception.DeviceNotFoundException;
import com.reboot.device.model.Device;
import com.reboot.device.model.DeviceChangeType;
import com.reboot.device.model.DeviceCondition;
import com.reboot.device.model.DeviceHistory;
import com.reboot.device.model.DeviceStatus;
import com.reboot.device.repository.DeviceHistoryRepository;
import com.reboot.device.repository.DeviceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import com.reboot.device.repository.OutboxRepository;
import com.reboot.device.model.OutboxMessage;
import com.reboot.device.service.DeviceAccessClient;
import com.reboot.device.exception.DeviceApiException;
import org.springframework.http.HttpStatus;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeviceServiceImplTest {

    @Mock
    private DeviceRepository devices;

    @Mock
    private DeviceHistoryRepository history;

    @Mock
    private OutboxRepository outbox;

    @Mock
    private DeviceAccessClient access;

    private DeviceServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new DeviceServiceImpl(devices, history, new ObjectMapper(), outbox, access);
    }

    @Test
    void createUsesTheAuthenticatedUserAndWritesCreationHistory() {
        UUID userId = UUID.randomUUID();
        when(devices.saveAndFlush(any(Device.class))).thenAnswer(invocation -> markPersisted(
                invocation.getArgument(0), UUID.randomUUID(), 0L));
        when(history.saveAndFlush(any(DeviceHistory.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DeviceResponse result = service.createDevice(userId, null,
                new DeviceCreateRequest("  Laptop ", " Brand ", " Model ", " private-serial ",
                        " Description ", null));

        ArgumentCaptor<Device> savedDevice = ArgumentCaptor.forClass(Device.class);
        verify(devices).saveAndFlush(savedDevice.capture());
        assertThat(savedDevice.getValue().getOwnerUserId()).isEqualTo(userId);
        assertThat(savedDevice.getValue().getOwnerOrganizationId()).isNull();
        assertThat(savedDevice.getValue().getDeviceType()).isEqualTo("Laptop");
        assertThat(savedDevice.getValue().getCondition()).isEqualTo(DeviceCondition.UNKNOWN);
        assertThat(result.id()).isNotNull();
        assertThat(result.status()).isEqualTo(DeviceStatus.ACTIVE);
        ArgumentCaptor<OutboxMessage> event = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).insert(event.capture(), eq(savedDevice.getValue().getCreatedAt()));
        assertThat(event.getValue().topic()).isEqualTo("device.registered.v1");
        assertThat(event.getValue().deviceId()).isEqualTo(result.id());
        assertThat(event.getValue().payload()).contains(event.getValue().eventId().toString())
                .doesNotContain("private-serial");

        ArgumentCaptor<DeviceHistory> historyEntry = ArgumentCaptor.forClass(DeviceHistory.class);
        verify(history).saveAndFlush(historyEntry.capture());
        assertThat(historyEntry.getValue().getChangeType()).isEqualTo(DeviceChangeType.CREATED);
        assertThat(historyEntry.getValue().getActorUserId()).isEqualTo(userId);
        assertThat(historyEntry.getValue().getId().getDeviceVersion()).isZero();
        assertThat(historyEntry.getValue().getChangedFields().path("fields"))
                .extracting(node -> node.asText())
                .contains("deviceType", "condition");
    }

    @Test
    void deviceLookupIsScopedToTheAuthenticatedUser() {
        UUID deviceId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        when(devices.findById(deviceId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getDeviceById(deviceId, userId))
                .isInstanceOf(DeviceNotFoundException.class);
        verify(devices).findById(deviceId);
    }

    @Test
    void updateChangesOnlyProvidedFieldsAndAuditsTheNewVersion() {
        UUID userId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        Device device = activeDevice(deviceId, userId, 3L);
        when(devices.findById(deviceId)).thenReturn(Optional.of(device));
        when(devices.saveAndFlush(device)).thenAnswer(invocation -> markPersisted(device, deviceId, 4L));
        when(history.saveAndFlush(any(DeviceHistory.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DeviceResponse result = service.updateDevice(deviceId, userId,
                new DeviceUpdateRequest(null, "New brand", null, null, null));

        assertThat(result.brand()).isEqualTo("New brand");
        assertThat(result.version()).isEqualTo(4L);
        ArgumentCaptor<DeviceHistory> historyEntry = ArgumentCaptor.forClass(DeviceHistory.class);
        verify(history).saveAndFlush(historyEntry.capture());
        assertThat(historyEntry.getValue().getId().getDeviceVersion()).isEqualTo(4L);
        assertThat(historyEntry.getValue().getChangedFields().path("fields").get(0).asText()).isEqualTo("brand");
    }

    @Test
    void archivedDevicesCannotBeUpdated() {
        UUID userId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        Device device = activeDevice(deviceId, userId, 0L);
        device.setStatus(DeviceStatus.ARCHIVED);
        when(devices.findById(deviceId)).thenReturn(Optional.of(device));

        assertThatThrownBy(() -> service.updateDevice(deviceId, userId,
                new DeviceUpdateRequest("Tablet", null, null, null, null)))
                .isInstanceOfSatisfying(DeviceBusinessException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo("DEVICE_ARCHIVED"));
        verify(devices, never()).saveAndFlush(any(Device.class));
        verify(history, never()).saveAndFlush(any(DeviceHistory.class));
    }

    @Test
    void archivePersistsStatusAndHistoryTogether() {
        UUID userId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        Device device = activeDevice(deviceId, userId, 0L);
        when(devices.findById(deviceId)).thenReturn(Optional.of(device));
        when(devices.saveAndFlush(device)).thenAnswer(invocation -> markPersisted(device, deviceId, 1L));
        when(history.saveAndFlush(any(DeviceHistory.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DeviceResponse result = service.archiveDevice(deviceId, userId);

        assertThat(result.status()).isEqualTo(DeviceStatus.ARCHIVED);
        ArgumentCaptor<DeviceHistory> historyEntry = ArgumentCaptor.forClass(DeviceHistory.class);
        verify(history).saveAndFlush(historyEntry.capture());
        assertThat(historyEntry.getValue().getChangeType()).isEqualTo(DeviceChangeType.STATUS_CHANGED);
        assertThat(historyEntry.getValue().getId().getDeviceVersion()).isEqualTo(1L);
    }

    @Test
    void listDefaultsMissingStatusToActiveAndUsesOwnerScope() {
        UUID userId = UUID.randomUUID();
        Device device = activeDevice(UUID.randomUUID(), userId, 0L);
        when(devices.findPersonalDevices(eq(userId), eq(DeviceStatus.ACTIVE), eq(null), any()))
                .thenReturn(new PageImpl<>(List.of(device), PageRequest.of(0, 10), 1));

        var page = service.listDevices(userId, null, null, null, 0, 10);

        assertThat(page.items()).hasSize(1);
        assertThat(page.pageSize()).isEqualTo(10);
    }

    @Test
    void anotherUserCannotUpdateDeviceOrProduceAnEvent() {
        UUID deviceId = UUID.randomUUID();
        when(devices.findById(deviceId)).thenReturn(Optional.of(activeDevice(deviceId, UUID.randomUUID(), 0L)));

        assertThatThrownBy(() -> service.updateDevice(deviceId, UUID.randomUUID(),
                new DeviceUpdateRequest("Tablet", null, null, null, null)))
                .isInstanceOfSatisfying(DeviceApiException.class,
                        error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(devices, never()).saveAndFlush(any(Device.class));
        verify(history, never()).saveAndFlush(any(DeviceHistory.class));
        verify(outbox, never()).insert(any(), any());
    }

    @Test
    void rejectedOrganizationRegistrationDoesNotWriteAnything() {
        UUID actor = UUID.randomUUID();
        UUID organization = UUID.randomUUID();
        org.mockito.Mockito.doThrow(DeviceAccessClient.forbidden())
                .when(access).requireMembership(organization, actor, true);
        var request = new DeviceCreateRequest("Laptop", null, null, null, null, null);

        assertThatThrownBy(() -> service.createDevice(actor, organization, request))
                .isInstanceOfSatisfying(DeviceApiException.class,
                        error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(devices, never()).saveAndFlush(any(Device.class));
        verify(outbox, never()).insert(any(), any());
    }

    private Device activeDevice(UUID deviceId, UUID ownerUserId, long version) {
        Device device = new Device(ownerUserId, null, "Laptop");
        ReflectionTestUtils.setField(device, "id", deviceId);
        ReflectionTestUtils.setField(device, "version", version);
        ReflectionTestUtils.setField(device, "createdAt", OffsetDateTime.now());
        ReflectionTestUtils.setField(device, "updatedAt", OffsetDateTime.now());
        return device;
    }

    private Device markPersisted(Device device, UUID id, long version) {
        ReflectionTestUtils.setField(device, "id", id);
        ReflectionTestUtils.setField(device, "version", version);
        ReflectionTestUtils.setField(device, "createdAt", OffsetDateTime.now());
        ReflectionTestUtils.setField(device, "updatedAt", OffsetDateTime.now());
        return device;
    }
}
