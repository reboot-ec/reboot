package com.reboot.recycling;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RecyclingServiceTest {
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
        when(device.eligible(deviceId, ownerId)).thenReturn(true);
        when(directory.activeRecyclingCenter(providerId)).thenReturn(true);
        when(store.create(any(), any(), any())).thenAnswer(call -> call.getArgument(0));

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
    void acceptanceRequiresConfirmedDeviceReservationAndPublicationHold() {
        RecyclingRequest requested = request(RecyclingStatus.REQUESTED, 1);
        RecyclingRequest accepted = request(RecyclingStatus.ACCEPTED, 2);
        when(store.find(id)).thenReturn(Optional.of(requested));
        when(directory.activeRecyclingCenter(providerId)).thenReturn(true);
        when(device.active(requested)).thenReturn(true);
        when(publication.held(requested)).thenReturn(true);
        when(store.transition(id, 1, RecyclingStatus.ACCEPTED, RecyclingHistory.ActorSide.PROVIDER, any()))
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
        RecyclingRequest processing = request(RecyclingStatus.PROCESSING, 4);
        RecyclingRequest completed = request(RecyclingStatus.COMPLETED, 5);
        UUID closureId = UUID.randomUUID();
        when(store.find(id)).thenReturn(Optional.of(processing));
        when(directory.activeRecyclingCenter(providerId)).thenReturn(true);
        when(publication.close(processing)).thenReturn(Optional.of(
                new PublicationClient.Closure(closureId, java.time.Instant.now(java.time.Clock.systemUTC()))));
        when(device.complete(processing, closureId, writer)).thenReturn(true);
        when(store.transition(id, 4, RecyclingStatus.COMPLETED, RecyclingHistory.ActorSide.PROVIDER, any()))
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
}
