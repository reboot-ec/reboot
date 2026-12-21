package com.reboot.publication.service;

import com.reboot.publication.dto.PageResponse;
import com.reboot.publication.dto.PublicationCreateRequest;
import com.reboot.publication.dto.PublicationResponse;
import com.reboot.publication.dto.PublicationUpdateRequest;
import com.reboot.publication.model.PublicationStatus;
import com.reboot.publication.model.PublicationType;

import java.util.UUID;

public interface PublicationService {

    PublicationResponse create(UUID actorUserId, PublicationCreateRequest request);

    PageResponse<PublicationResponse> listPublic(PublicationType type, String category, String location,
                                                  int page, int pageSize);

    PageResponse<PublicationResponse> listMine(UUID actorUserId, UUID organizationId, PublicationStatus status, PublicationType type,
                                                int page, int pageSize);

    PublicationResponse get(UUID publicationId, UUID actorUserId);

    PublicationResponse update(UUID publicationId, UUID actorUserId, PublicationUpdateRequest request);

    PublicationResponse confirmAiDraft(UUID publicationId, UUID actorUserId);

    PublicationResponse publish(UUID publicationId, UUID actorUserId);

    PublicationResponse close(UUID publicationId, UUID actorUserId);

    PublicationResponse cancel(UUID publicationId, UUID actorUserId);
}
