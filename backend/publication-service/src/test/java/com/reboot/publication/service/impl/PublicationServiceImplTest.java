package com.reboot.publication.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reboot.publication.dto.PublicationCreateRequest;
import com.reboot.publication.dto.PublicationUpdateRequest;
import com.reboot.publication.exception.PublicationApiException;
import com.reboot.publication.model.Publication;
import com.reboot.publication.model.PublicationOutbox;
import com.reboot.publication.model.PublicationStatus;
import com.reboot.publication.model.PublicationType;
import com.reboot.publication.repository.PublicationOutboxRepository;
import com.reboot.publication.repository.PublicationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PublicationServiceImplTest {

    @Mock
    private PublicationRepository publications;

    @Mock
    private PublicationOutboxRepository outbox;

    @Mock
    private com.reboot.publication.service.PublicationAccessClient access;
    @Mock
    private com.reboot.publication.repository.DeviceObservations observations;

    private PublicationServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PublicationServiceImpl(publications, outbox, new ObjectMapper(), access, observations);
    }

    @Test
    void createsPersonalDraftFromAuthenticatedActorAndUsesDefaultCurrency() {
        UUID actorId = UUID.randomUUID();
        PublicationCreateRequest request = new PublicationCreateRequest(null, null, PublicationType.SALE,
                "  laptop  ", null, null, null, null, null, null, false);
        when(publications.saveAndFlush(any(Publication.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.create(actorId, request);

        ArgumentCaptor<Publication> saved = ArgumentCaptor.forClass(Publication.class);
        verify(publications).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getOwnerUserId()).isEqualTo(actorId);
        assertThat(saved.getValue().getOwnerOrganizationId()).isNull();
        assertThat(saved.getValue().getTitle()).isEqualTo("laptop");
        assertThat(saved.getValue().getStatus()).isEqualTo(PublicationStatus.DRAFT);
        assertThat(saved.getValue().getCurrency()).isEqualTo("USD");
    }

    @Test
    void doesNotCreateWhenDeviceOrOrganizationAuthorizationCannotBeVerified() {
        UUID actorId = UUID.randomUUID();
        PublicationCreateRequest withDevice = new PublicationCreateRequest(UUID.randomUUID(), null,
                PublicationType.DONATION, null, null, null, null, null, null, null, false);
        PublicationCreateRequest withOrganization = new PublicationCreateRequest(null, UUID.randomUUID(),
                PublicationType.DONATION, null, null, null, null, null, null, null, false);

        var failure = new PublicationApiException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE", "Unknown");
        when(access.verifyDevice(withDevice.deviceId(), null, actorId)).thenThrow(failure);
        org.mockito.Mockito.doThrow(failure).when(access).requireMembership(withOrganization.organizationId(), actorId, true);
        assertThatThrownBy(() -> service.create(actorId, withDevice))
                .isInstanceOf(PublicationApiException.class)
                .satisfies(error -> assertThat(((PublicationApiException) error).getStatus())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        assertThatThrownBy(() -> service.create(actorId, withOrganization))
                .isInstanceOf(PublicationApiException.class)
                .satisfies(error -> assertThat(((PublicationApiException) error).getStatus())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        verify(publications, never()).saveAndFlush(any(Publication.class));
    }

    @Test
    void hidesPrivateDraftFromNonOwner() {
        UUID publicationId = UUID.randomUUID();
        Publication draft = new Publication(null, UUID.randomUUID(), null, PublicationType.SALE);
        when(publications.findById(publicationId)).thenReturn(Optional.of(draft));

        assertThatThrownBy(() -> service.get(publicationId, UUID.randomUUID()))
                .isInstanceOf(PublicationApiException.class)
                .satisfies(error -> assertThat(((PublicationApiException) error).getStatus())
                        .isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.get(publicationId, null))
                .isInstanceOf(PublicationApiException.class)
                .satisfies(error -> assertThat(((PublicationApiException) error).getStatus())
                        .isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void allowsOrganizationMembersToReadButRequiresWriteMembershipForUpdates() {
        UUID actorId = UUID.randomUUID();
        UUID organizationId = UUID.randomUUID();
        UUID publicationId = UUID.randomUUID();
        Publication draft = new Publication(null, UUID.randomUUID(), organizationId, PublicationType.SALE);
        ReflectionTestUtils.setField(draft, "id", publicationId);
        when(publications.findById(publicationId)).thenReturn(Optional.of(draft));
        var forbidden = new PublicationApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access is forbidden.");
        org.mockito.Mockito.doAnswer(invocation -> {
            if (invocation.getArgument(2, Boolean.class)) {
                throw forbidden;
            }
            return null;
        }).when(access).requireMembership(eq(organizationId), eq(actorId), anyBoolean());

        assertThat(service.get(publicationId, actorId).id()).isEqualTo(publicationId);
        assertThatThrownBy(() -> service.update(publicationId, actorId,
                new PublicationUpdateRequest("Changed title", null, null, null, null, null, null, null)))
                .isInstanceOf(PublicationApiException.class)
                .satisfies(error -> assertThat(((PublicationApiException) error).getStatus())
                        .isEqualTo(HttpStatus.FORBIDDEN));

        verify(access).requireMembership(organizationId, actorId, false);
        verify(access).requireMembership(organizationId, actorId, true);
        verify(publications, never()).saveAndFlush(any(Publication.class));
    }

    @Test
    void requiresAiConfirmationAndWritesOutboxAtomicallyOnPublish() {
        UUID actorId = UUID.randomUUID();
        UUID publicationId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        when(access.verifyDevice(deviceId, null, actorId)).thenReturn(
                new com.reboot.publication.service.PublicationAccessClient.DeviceState(deviceId, "ACTIVE", "WORKING", 1L, 1L));
        when(observations.observe(deviceId, 1L, false, true)).thenReturn(true);
        Publication draft = new Publication(deviceId, actorId, null, PublicationType.SALE);
        draft.bindRevision(1L);
        draft.setAiGenerated(true);
        ReflectionTestUtils.setField(draft, "id", publicationId);
        when(publications.findById(publicationId)).thenReturn(Optional.of(draft));
        when(publications.saveAndFlush(any(Publication.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(outbox.save(any(PublicationOutbox.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThatThrownBy(() -> service.publish(publicationId, actorId))
                .isInstanceOf(PublicationApiException.class)
                .satisfies(error -> assertThat(((PublicationApiException) error).getCode())
                        .isEqualTo("AI_CONFIRMATION_REQUIRED"));

        service.confirmAiDraft(publicationId, actorId);
        assertThat(service.publish(publicationId, actorId).status()).isEqualTo(PublicationStatus.PUBLISHED);

        ArgumentCaptor<PublicationOutbox> event = ArgumentCaptor.forClass(PublicationOutbox.class);
        verify(outbox).save(event.capture());
        assertThat(event.getValue().getTopic())
                .isEqualTo(com.reboot.publication.event.PublicationEventTopics.ALL_PUBLICATION_EVENTS);
        assertThat(event.getValue().getPayload().path("eventType").asText())
                .isEqualTo("publication.published.v1");
        assertThat(event.getValue().getPayload().path("data").path("publicationId").asText())
                .isEqualTo(publicationId.toString());
    }

    @Test
    void onlyAllowsEditingDrafts() {
        UUID actorId = UUID.randomUUID();
        UUID publicationId = UUID.randomUUID();
        Publication published = new Publication(null, actorId, null, PublicationType.SALE);
        published.setStatus(PublicationStatus.PUBLISHED);
        when(publications.findById(publicationId)).thenReturn(Optional.of(published));
        PublicationUpdateRequest update = new PublicationUpdateRequest("new title", null, null, null, null,
                null, null, null);

        assertThatThrownBy(() -> service.update(publicationId, actorId, update))
                .isInstanceOf(PublicationApiException.class)
                .satisfies(error -> assertThat(((PublicationApiException) error).getCode())
                        .isEqualTo("INVALID_STATUS_TRANSITION"));
        verify(publications, never()).saveAndFlush(any(Publication.class));
    }

    @Test
    void cancellingDraftIsTerminalAndEmitsOnlyOneCancellationEvent() {
        UUID actorId = UUID.randomUUID();
        UUID publicationId = UUID.randomUUID();
        Publication draft = new Publication(null, actorId, null, PublicationType.DONATION);
        ReflectionTestUtils.setField(draft, "id", publicationId);
        when(publications.findById(publicationId)).thenReturn(Optional.of(draft));
        when(publications.saveAndFlush(draft)).thenReturn(draft);
        when(outbox.save(any(PublicationOutbox.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(service.cancel(publicationId, actorId).status()).isEqualTo(PublicationStatus.CANCELLED);
        assertThatThrownBy(() -> service.cancel(publicationId, actorId))
                .isInstanceOf(PublicationApiException.class)
                .satisfies(error -> assertThat(((PublicationApiException) error).getCode())
                        .isEqualTo("INVALID_STATUS_TRANSITION"));

        ArgumentCaptor<PublicationOutbox> event = ArgumentCaptor.forClass(PublicationOutbox.class);
        verify(outbox).save(event.capture());
        assertThat(event.getValue().getPayload().path("eventType").asText())
                .isEqualTo("publication.cancelled.v1");
        verify(publications).saveAndFlush(draft);
    }

    @Test
    void requiresDeviceBeforePublishing() {
        UUID actorId = UUID.randomUUID();
        UUID publicationId = UUID.randomUUID();
        Publication draft = new Publication(null, actorId, null, PublicationType.DONATION);
        ReflectionTestUtils.setField(draft, "id", publicationId);
        when(publications.findById(publicationId)).thenReturn(Optional.of(draft));
        assertThatThrownBy(() -> service.publish(publicationId, actorId))
                .hasMessageContaining("device is required");
        verify(access).requireScope(actorId, null);
        org.mockito.Mockito.verifyNoMoreInteractions(access);
        org.mockito.Mockito.verifyNoInteractions(outbox);
        UUID device = UUID.randomUUID();
        when(access.verifyDevice(device, null, actorId)).thenReturn(
                new com.reboot.publication.service.PublicationAccessClient.DeviceState(device, "ACTIVE", "WORKING", 1L, 1L));
        when(observations.observe(device, 1L, false, true)).thenReturn(true);
        when(publications.saveAndFlush(draft)).thenReturn(draft);
        service.update(publicationId, actorId, new PublicationUpdateRequest(null, null, null, null, null, null, null, device));
        assertThat(draft.getDeviceId()).isEqualTo(device);
    }
}
