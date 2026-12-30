package com.reboot.recycling;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RecyclingServiceTest {
    private final Map<String, RecyclingCommand> commands = new HashMap<>();
    private final Map<UUID, RecyclingRequest> requests = new HashMap<>();
    private RecyclingStore store;
    private RecyclingSecurity security;
    private Directory directory;
    private DeviceClient device;
    private PublicationClient publication;
    private RecyclingService service;
    private UUID id;
    private UUID deviceId;
    private UUID ownerId;
    private UUID providerId;
    private RecyclingService.Actor owner;
    private RecyclingService.Actor writer;

    @BeforeEach
    void setUp() {
        store = mock(RecyclingStore.class);
        security = mock(RecyclingSecurity.class);
        directory = mock(Directory.class);
        device = mock(DeviceClient.class);
        publication = mock(PublicationClient.class);
        service = new RecyclingService(store, security, directory, device, publication);
        commands.clear();
        requests.clear();
        when(store.command(any(), any(), any())).thenAnswer(call -> Optional.ofNullable(commands.get(
                call.getArgument(0) + ":" + call.getArgument(1) + ":" + call.getArgument(2))));
        when(store.recordCommand(any())).thenAnswer(call -> {
            RecyclingCommand command = call.getArgument(0);
            return commands.putIfAbsent(command.actorId() + ":" + command.actorScope() + ":" + command.idempotencyKey(),
                    command) == null;
        });
        doAnswer(call -> {
            UUID actorId = call.getArgument(0);
            String actorScope = call.getArgument(1);
            UUID key = call.getArgument(2);
            RecyclingCommand old = commands.get(actorId + ":" + actorScope + ":" + key);
            commands.put(actorId + ":" + actorScope + ":" + key, new RecyclingCommand(old.id(), old.actorId(),
                    old.actorScope(), old.idempotencyKey(), old.commandType(), old.requestFingerprint(),
                    old.recyclingId(), call.getArgument(3), call.getArgument(4), call.getArgument(5)));
            return null;
        }).when(store).finishCommand(any(), any(), any(), any(), any(), any());
        when(store.beginOperation(any())).thenReturn(true);
        when(store.find(any())).thenAnswer(call -> Optional.ofNullable(requests.get(call.getArgument(0))));
        when(directory.activeRecyclingCenter(any())).thenReturn(true);
        when(device.eligibility(any(), any())).thenAnswer(call -> new DeviceClient.Eligibility(
                call.getArgument(0), call.getArgument(1), null, 2, "ACTIVE", false));
        id = UUID.randomUUID();
        deviceId = UUID.randomUUID();
        ownerId = UUID.randomUUID();
        providerId = UUID.randomUUID();
        owner = new RecyclingService.Actor(ownerId, null);
        writer = new RecyclingService.Actor(UUID.randomUUID(), providerId);
    }

    @Test
    void createsARequestedRequest() {
        UUID key = UUID.randomUUID();
        RecyclingService.CreateRequest input = new RecyclingService.CreateRequest(deviceId, providerId, "Recycle device");
        when(device.eligibility(deviceId, ownerId)).thenReturn(new DeviceClient.Eligibility(
                deviceId, ownerId, null, 2, "ACTIVE", false));
        when(directory.activeRecyclingCenter(providerId)).thenReturn(true);
        when(store.create(any(), any(), any())).thenAnswer(call -> {
            RecyclingRequest created = call.getArgument(0);
            requests.put(created.id(), created);
            return created;
        });

        RecyclingService.Created created = service.submit(owner, key, input);

        assertTrue(created.fresh());
        assertEquals(RecyclingStatus.REQUESTED, created.request().status());
        verify(device).registerConsent(any(), eq(owner));
    }

    @Test
    void reusingAnIdempotencyKeyWithChangedPayloadReturnsConflict() {
        UUID key = UUID.randomUUID();
        RecyclingService.CreateRequest first = new RecyclingService.CreateRequest(deviceId, providerId, "First note");
        RecyclingService.CreateRequest changed = new RecyclingService.CreateRequest(deviceId, providerId, "Changed note");
        service.submit(owner, key, first);

        RecyclingService.Failure failure = assertThrows(RecyclingService.Failure.class,
                () -> service.submit(owner, key, changed));

        assertEquals(409, failure.status());
    }

    @Test
    void retryingTheSameCreateKeyDoesNotCallDeviceTwice() {
        UUID key = UUID.randomUUID();
        RecyclingService.CreateRequest input = new RecyclingService.CreateRequest(deviceId, providerId, "Same request");
        when(store.create(any(), any(), any())).thenAnswer(call -> {
            RecyclingRequest created = call.getArgument(0);
            requests.put(created.id(), created);
            return created;
        });
        service.submit(owner, key, input);

        service.submit(owner, key, input);

        verify(device, times(1)).registerConsent(any(), eq(owner));
    }

    @Test
    void rejectsMissingBlankAndOversizedNotesAsBadRequest() {
        assertEquals(400, assertThrows(RecyclingService.Failure.class,
                () -> service.submit(owner, UUID.randomUUID(),
                        new RecyclingService.CreateRequest(deviceId, providerId, null))).status());
        assertEquals(400, assertThrows(RecyclingService.Failure.class,
                () -> service.submit(owner, UUID.randomUUID(),
                        new RecyclingService.CreateRequest(deviceId, providerId, "  \t "))).status());
        assertEquals(400, assertThrows(RecyclingService.Failure.class,
                () -> service.submit(owner, UUID.randomUUID(),
                        new RecyclingService.CreateRequest(deviceId, providerId, "x".repeat(1001)))).status());
        verifyNoInteractions(device);
    }

    @Test
    void duplicateActiveDeviceRequestIsRejectedBeforeExternalCalls() {
        when(store.activeRequest(deviceId)).thenReturn(true);

        RecyclingService.Failure failure = assertThrows(RecyclingService.Failure.class,
                () -> service.submit(owner, UUID.randomUUID(),
                        new RecyclingService.CreateRequest(deviceId, providerId, "Second request")));

        assertEquals(409, failure.status());
        verify(device, never()).eligibility(any(), any());
    }

    @Test
    void deviceDependencyFailureLeavesCreationPendingForRecovery() {
        doThrow(new RecyclingService.Failure(RecyclingService.Error.DEPENDENCY_UNAVAILABLE))
                .when(device).registerConsent(any(), eq(owner));
        when(store.activeRequest(deviceId)).thenReturn(false);
        when(store.operation(deviceId)).thenReturn(Optional.empty());

        RecyclingService.Created created = service.submit(owner, UUID.randomUUID(),
                new RecyclingService.CreateRequest(deviceId, providerId, "Retry consent"));

        assertEquals("CONSENT", created.pendingAction());
        assertEquals(RecyclingStatus.REQUESTED, created.request().status());
        verify(store, never()).create(any(), any(), any());
    }

    @Test
    void publicationDependencyFailureLeavesAcceptancePending() {
        RecyclingRequest requested = requestWithPublication(RecyclingStatus.REQUESTED, 1);
        when(store.find(id)).thenReturn(Optional.of(requested));
        when(device.active(requested)).thenReturn(true);
        doThrow(new RecyclingService.Failure(RecyclingService.Error.DEPENDENCY_UNAVAILABLE))
                .when(publication).hold(requested);

        RecyclingService.Command command = new RecyclingService.Command(UUID.randomUUID(), writer, id,
                RecyclingService.Action.ACCEPT, 1);
        RecyclingRequest result = service.execute(command);

        assertEquals(RecyclingStatus.REQUESTED, result.status());
        assertEquals("accept", service.pendingAction(command));
        verify(store, never()).transition(any(), anyLong(), any(), any(), any());
    }

    @Test
    void acceptanceRequiresConfirmedDeviceReservationAndPublicationHold() {
        RecyclingRequest requested = requestWithPublication(RecyclingStatus.REQUESTED, 1);
        RecyclingRequest accepted = requestWithPublication(RecyclingStatus.ACCEPTED, 2);
        when(store.find(id)).thenReturn(Optional.of(requested));
        when(directory.activeRecyclingCenter(providerId)).thenReturn(true);
        when(device.active(requested)).thenReturn(true);
        when(publication.held(requested)).thenReturn(true);
        when(store.transition(eq(id), eq(1L), eq(RecyclingStatus.ACCEPTED),
                eq(RecyclingHistory.ActorSide.PROVIDER), any()))
                .thenReturn(accepted);

        RecyclingRequest result = service.execute(new RecyclingService.Command(UUID.randomUUID(), writer, id,
                RecyclingService.Action.ACCEPT, 1));

        assertEquals(RecyclingStatus.ACCEPTED, result.status());
        verify(device).reserve(requested);
        verify(publication).hold(requested);
    }

    @Test
    void cancellationAfterReceptionReturnsUnprocessableTransition() {
        when(store.find(id)).thenReturn(Optional.of(request(RecyclingStatus.RECEIVED, 3)));

        RecyclingService.Failure failure = assertThrows(RecyclingService.Failure.class,
                () -> service.execute(new RecyclingService.Command(UUID.randomUUID(), owner, id,
                        RecyclingService.Action.CANCEL, 3)));

        assertEquals(422, failure.status());
        verify(device, never()).release(any());
        verify(publication, never()).release(any());
    }

    @Test
    void completionRequiresPublicationClosureProofBeforeDeviceCompletion() {
        RecyclingRequest processing = requestWithPublication(RecyclingStatus.PROCESSING, 4);
        RecyclingRequest completed = requestWithPublication(RecyclingStatus.COMPLETED, 5);
        UUID closureId = UUID.randomUUID();
        when(store.find(id)).thenReturn(Optional.of(processing));
        when(directory.activeRecyclingCenter(providerId)).thenReturn(true);
        when(publication.close(processing)).thenReturn(Optional.of(
                new PublicationClient.Closure(closureId, java.time.Instant.now(java.time.Clock.systemUTC()))));
        when(device.complete(processing, closureId, writer)).thenReturn(true);
        when(store.transition(eq(id), eq(4L), eq(RecyclingStatus.COMPLETED),
                eq(RecyclingHistory.ActorSide.PROVIDER), any()))
                .thenReturn(completed);

        RecyclingRequest result = service.execute(new RecyclingService.Command(UUID.randomUUID(), writer, id,
                RecyclingService.Action.COMPLETE, 4));

        assertEquals(RecyclingStatus.COMPLETED, result.status());
        verify(publication).close(processing);
        verify(device).complete(processing, closureId, writer);
    }

    private RecyclingRequest request(RecyclingStatus status, long version) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return new RecyclingRequest(id, deviceId, ownerId, providerId, 0, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), status, version, "Test request", now, now);
    }

    private RecyclingRequest requestWithPublication(RecyclingStatus status, long version) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return new RecyclingRequest(id, deviceId, ownerId, providerId, UUID.randomUUID(), 1L,
                java.time.Instant.now(), 0, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), status, version, "Test request", now, now);
    }
}
