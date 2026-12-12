package com.reboot.publication.repository;

import com.reboot.publication.model.PublicationOutbox;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface PublicationOutboxRepository extends JpaRepository<PublicationOutbox, UUID> {
}
