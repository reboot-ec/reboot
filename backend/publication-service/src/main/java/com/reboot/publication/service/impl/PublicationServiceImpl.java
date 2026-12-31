package com.reboot.publication.service.impl;

import com.reboot.common.events.EventMetadata;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.reboot.publication.dto.PageResponse;
import com.reboot.publication.dto.PublicationCreateRequest;
import com.reboot.publication.dto.PublicationResponse;
import com.reboot.publication.dto.PublicationUpdateRequest;
import com.reboot.publication.event.PublicationEventTopics;
import com.reboot.publication.exception.PublicationApiException;
import com.reboot.publication.model.Publication;
import com.reboot.publication.model.PublicationOutbox;
import com.reboot.publication.model.PublicationStatus;
import com.reboot.publication.model.PublicationType;
import com.reboot.publication.repository.PublicationOutboxRepository;
import com.reboot.publication.repository.PublicationRepository;
import com.reboot.publication.service.PublicationService;
import com.reboot.publication.service.PublicationAccessClient;
import com.reboot.publication.repository.DeviceObservations;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Service
public class PublicationServiceImpl implements PublicationService {

    private final PublicationRepository publications;
    private final PublicationOutboxRepository outbox;
    private final ObjectMapper objectMapper;
    private final PublicationAccessClient access;
    private final DeviceObservations observations;

    public PublicationServiceImpl(PublicationRepository publications, PublicationOutboxRepository outbox,
                                  ObjectMapper objectMapper, PublicationAccessClient access,
                                  DeviceObservations observations) {
        this.access = access;
        this.observations = observations;
        this.publications = publications;
        this.outbox = outbox;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public PublicationResponse create(UUID actorUserId, PublicationCreateRequest request) {
        if (actorUserId == null) {
            throw unauthorized();
        }
        access.requireScope(actorUserId, request.organizationId());
        if (request.organizationId() != null) {
            access.requireMembership(request.organizationId(), actorUserId, true);
        }
        Publication publication = new Publication(request.deviceId(), actorUserId, request.organizationId(),
                request.publicationType());
        publication.setTitle(clean(request.title()));
        publication.setDescription(clean(request.description()));
        publication.setCategory(clean(request.category()));
        publication.setDeviceCondition(clean(request.deviceCondition()));
        publication.setLocation(clean(request.location()));
        publication.setPrice(request.price());
        publication.setCurrency(request.currency() == null ? "USD" : request.currency());
        publication.setAiGenerated(request.aiGenerated());
        if (publication.getDeviceId() != null) {
            verifyDevice(publication, actorUserId, true);
        }
        Publication saved = publications.saveAndFlush(publication);
        checkBarrier(saved);
        return toResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<PublicationResponse> listPublic(PublicationType type, String category, String location,
                                                         int page, int pageSize) {
        Page<Publication> results = publications.findPublications(type, clean(category), clean(location),
                PageRequest.of(page, pageSize));
        return mapPage(results);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<PublicationResponse> listMine(UUID actorUserId, UUID organizationId, PublicationStatus status,
                                                       PublicationType type, int page, int pageSize) {
        requireActor(actorUserId);
        access.requireScope(actorUserId, organizationId);
        if (organizationId != null) {
            access.requireMembership(organizationId, actorUserId, false);
            return mapPage(publications.findOwnedByOrganization(organizationId, status, type, PageRequest.of(page, pageSize)));
        }
        return mapPage(publications.findOwnedByUser(actorUserId, status, type, PageRequest.of(page, pageSize)));
    }

    @Override
    @Transactional(readOnly = true)
    public PublicationResponse get(UUID publicationId, UUID actorUserId) {
        Publication publication = find(publicationId);
        if (publication.getHeldAttempt() != null || publications.recyclingHeld(publicationId)) throw notFound();
        if (publication.getStatus() != PublicationStatus.PUBLISHED) {
            authorize(publication, actorUserId, false);
        }
        return toResponse(publication);
    }

    @Override
    @Transactional
    public PublicationResponse update(UUID publicationId, UUID actorUserId, PublicationUpdateRequest request) {
        Publication publication = findOwned(publicationId, actorUserId);
        requireStatus(publication, PublicationStatus.DRAFT, PublicationStatus.PENDING_CONFIRMATION);
        if (request.title() == null && request.description() == null && request.category() == null
                && request.deviceCondition() == null && request.location() == null && request.price() == null
                && request.currency() == null && request.deviceId() == null) {
            throw conflict("EMPTY_UPDATE", "At least one publication field must be provided.");
        }
        if (request.title() != null) {
            publication.setTitle(clean(request.title()));
        }
        if (request.description() != null) {
            publication.setDescription(clean(request.description()));
        }
        if (request.category() != null) {
            publication.setCategory(clean(request.category()));
        }
        if (request.deviceCondition() != null) {
            publication.setDeviceCondition(clean(request.deviceCondition()));
        }
        if (request.location() != null) {
            publication.setLocation(clean(request.location()));
        }
        if (request.price() != null) {
            publication.setPrice(request.price());
        }
        if (request.currency() != null) {
            publication.setCurrency(request.currency());
        }
        if (request.deviceId() != null && !request.deviceId().equals(publication.getDeviceId())) {
            if (publication.getDeviceId() != null || publication.getStatus() != PublicationStatus.DRAFT) {
                throw conflict("DEVICE_ASSIGNMENT_CONFLICT", "Cannot replace the device.");
            }
            publication.attachDevice(request.deviceId());
            verifyDevice(publication, actorUserId, true);
        }
        var saved = publications.saveAndFlush(publication);
        checkBarrier(saved);
        return toResponse(saved);
    }

    @Override
    @Transactional
    public PublicationResponse confirmAiDraft(UUID publicationId, UUID actorUserId) {
        Publication publication = findOwned(publicationId, actorUserId);
        requireStatus(publication, PublicationStatus.DRAFT, PublicationStatus.PENDING_CONFIRMATION);
        if (!publication.isAiGenerated()) {
            throw conflict("NOT_AI_GENERATED", "Only AI-generated drafts require explicit confirmation.");
        }
        publication.setUserConfirmed(true);
        return toResponse(publications.saveAndFlush(publication));
    }

    @Override
    @Transactional
    public PublicationResponse publish(UUID publicationId, UUID actorUserId) {
        Publication publication = findOwned(publicationId, actorUserId);
        requireStatus(publication, PublicationStatus.DRAFT, PublicationStatus.PENDING_CONFIRMATION);
        if (publication.isAiGenerated() && !publication.isUserConfirmed()) {
            throw conflict("AI_CONFIRMATION_REQUIRED", "Review and confirm the AI-generated draft before publishing.");
        }
        if (publication.getDeviceId() == null) {
            throw conflict("DEVICE_REQUIRED", "A device is required to publish.");
        }
        verifyDevice(publication, actorUserId, false);
        publication.setStatus(PublicationStatus.PUBLISHED);
        Publication saved = publications.saveAndFlush(publication);
        enqueueEvent(saved, "publication.published.v1");
        return toResponse(saved);
    }

    @Override
    @Transactional
    public PublicationResponse close(UUID publicationId, UUID actorUserId) {
        Publication publication = findOwned(publicationId, actorUserId);
        return closeLocked(publication);
    }

    // Both callers have already authorized and guarded their respective transitions.
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    PublicationResponse closeLocked(Publication publication) {
        requireStatus(publication, PublicationStatus.PUBLISHED);
        publication.setStatus(PublicationStatus.CLOSED);
        Publication saved = publications.saveAndFlush(publication);
        enqueueEvent(saved, "publication.closed.v1");
        return toResponse(saved);
    }

    @Override
    @Transactional
    public PublicationResponse cancel(UUID publicationId, UUID actorUserId) {
        Publication publication = findOwned(publicationId, actorUserId);
        requireStatus(publication, PublicationStatus.DRAFT, PublicationStatus.PENDING_CONFIRMATION,
                PublicationStatus.PUBLISHED);
        publication.setStatus(PublicationStatus.CANCELLED);
        Publication saved = publications.saveAndFlush(publication);
        enqueueEvent(saved, "publication.cancelled.v1");
        return toResponse(saved);
    }

    private Publication findOwned(UUID publicationId, UUID actorUserId) {
        requireActor(actorUserId);
        Publication publication = find(publicationId);
        authorize(publication, actorUserId, true);
        requireAvailable(publication);
        return publication;
    }

    private void authorize(Publication publication, UUID actor, boolean write) {
        if (actor == null) {
            throw notFound();
        }
        access.requireScope(actor, publication.getOwnerOrganizationId());
        if (publication.getOwnerOrganizationId() != null) {
            access.requireMembership(publication.getOwnerOrganizationId(), actor, write);
        } else if (!actor.equals(publication.getOwnerUserId())) {
            throw notFound();
        }
    }

    private void requireAvailable(Publication publication) {
        if (publication.getHeldAttempt() != null || publications.recyclingHeld(publication.getId())) {
            throw conflict("PUBLICATION_HELD", "Listing is held.");
        }
    }

    // A separate READ COMMITTED statement after the insert sees a concurrent closure
    // even if the active unique index made the insert wait.
    private void checkBarrier(Publication publication) {
        if (publication.getOwnershipRevision() != null && publications.closedRevision(
                publication.getDeviceId(), publication.getOwnershipRevision())) throw stale();
    }

    private static PublicationApiException stale() {
        return conflict("OWNERSHIP_REVISION_CONFLICT", "Ownership revision is stale or closed.");
    }

    private void verifyDevice(Publication publication, UUID actor, boolean attach) {
        var state = access.verifyDevice(publication.getDeviceId(), publication.getOwnerOrganizationId(), actor);
        if (state.ownershipRevision() == null || state.ownershipRevision() <= 0) {
            throw new PublicationApiException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                    "Device ownership evidence unavailable.");
        }
        if (attach) publication.bindRevision(state.ownershipRevision());
        else if (!state.ownershipRevision().equals(publication.getOwnershipRevision())) throw stale();
        if (!observations.observe(state.id(), state.version(), false, true)
                || (publication.getDeviceCondition() != null
                && !state.condition().equals(publication.getDeviceCondition()))) {
            throw conflict("DEVICE_CHANGED", "Device state has changed.");
        }
        publication.setDeviceCondition(state.condition());
    }

    private Publication find(UUID publicationId) {
        return publications.findById(publicationId).orElseThrow(PublicationServiceImpl::notFound);
    }

    private void requireStatus(Publication publication, PublicationStatus... allowed) {
        for (PublicationStatus status : allowed) {
            if (publication.getStatus() == status) {
                return;
            }
        }
        throw conflict("INVALID_STATUS_TRANSITION", "The operation is not allowed from the current status.");
    }

    @Transactional
    public void invalidateDevice(UUID eventId, String type, UUID deviceId, long version) {
        if (observations.firstDelivery(eventId, type)
                && observations.observe(deviceId, version, "device.archived.v1".equals(type), false)) {
            publications.lockActive(deviceId, List.of(PublicationStatus.DRAFT,
                    PublicationStatus.PENDING_CONFIRMATION, PublicationStatus.PUBLISHED)).ifPresent(publication -> {
                requireAvailable(publication);
                publication.setStatus(PublicationStatus.CANCELLED);
                enqueueEvent(publications.saveAndFlush(publication), "publication.cancelled.v1");
            });
        }
    }

    private void enqueueEvent(Publication publication, String eventType) {
        UUID eventId = UUID.randomUUID();
        OffsetDateTime occurredAt = OffsetDateTime.now(ZoneOffset.UTC);
        ObjectNode event = objectMapper.createObjectNode();
        EventMetadata.write(event, eventId, eventType, occurredAt);
        event.putObject("data")
                .put("publicationId", publication.getId().toString())
                .put("version", publication.getVersion())
                .put("publicationType", publication.getPublicationType().name())
                .put("status", publication.getStatus().name());
        outbox.save(new PublicationOutbox(eventId, publication.getId(),
                PublicationEventTopics.ALL_PUBLICATION_EVENTS, event));
    }

    private PageResponse<PublicationResponse> mapPage(Page<Publication> page) {
        List<PublicationResponse> items = page.getContent().stream().map(PublicationServiceImpl::toResponse).toList();
        return new PageResponse<>(items, page.getNumber(), page.getSize(), page.getTotalElements(),
                page.getTotalPages());
    }

    private static PublicationResponse toResponse(Publication publication) {
        return new PublicationResponse(publication.getId(), publication.getDeviceId(),
                publication.getPublicationType(), publication.getStatus(), publication.getTitle(),
                publication.getDescription(), publication.getCategory(), publication.getDeviceCondition(),
                publication.getLocation(), publication.getPrice(), publication.getCurrency(),
                publication.isAiGenerated(), publication.isUserConfirmed(), publication.getVersion(),
                publication.getCreatedAt(), publication.getUpdatedAt());
    }

    private static String clean(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static void requireActor(UUID actorUserId) {
        if (actorUserId == null) {
            throw unauthorized();
        }
    }

    private static PublicationApiException unauthorized() {
        return new PublicationApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is required.");
    }

    private static PublicationApiException notFound() {
        return new PublicationApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "The publication was not found.");
    }

    private static PublicationApiException conflict(String code, String message) {
        return new PublicationApiException(HttpStatus.CONFLICT, code, message);
    }

}
