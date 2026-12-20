package com.reboot.publication.repository;

import com.reboot.publication.model.PublicationMedia;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PublicationMediaRepository extends JpaRepository<PublicationMedia, UUID> {

    List<PublicationMedia> findByPublicationIdOrderByDisplayOrderAsc(UUID publicationId);
}
