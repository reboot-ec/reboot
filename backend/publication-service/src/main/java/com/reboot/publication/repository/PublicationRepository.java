package com.reboot.publication.repository;

import com.reboot.publication.model.Publication;
import com.reboot.publication.model.PublicationStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PublicationRepository extends JpaRepository<Publication, UUID> {

    List<Publication> findByDeviceId(UUID deviceId);

    List<Publication> findByOwnerUserId(UUID ownerUserId);

    List<Publication> findByOwnerOrganizationId(UUID ownerOrganizationId);

    List<Publication> findByStatus(PublicationStatus status);
}
