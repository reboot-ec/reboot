package com.reboot.publication.service.impl;

import com.reboot.publication.model.Publication;
import com.reboot.publication.model.PublicationStatus;
import com.reboot.publication.model.PublicationType;
import com.reboot.publication.repository.PublicationRepository;
import com.reboot.publication.service.PublicationAccessClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RecyclingHoldServiceTest {
    @Mock PublicationRepository publications;
    @Mock PublicationAccessClient access;
    @Mock PublicationServiceImpl lifecycle;
    @Mock JdbcTemplate jdbc;

    @Test
    void eligibilityRejectsNonRecyclingPublication() {
        UUID id = UUID.randomUUID();
        Publication publication = new Publication(UUID.randomUUID(), UUID.randomUUID(), null, PublicationType.DONATION);
        publication.setStatus(PublicationStatus.PUBLISHED);
        publication.bindRevision(1);
        when(publications.findById(id)).thenReturn(java.util.Optional.of(publication));
        RecyclingHoldService service = new RecyclingHoldService(publications, access, lifecycle, jdbc);

        assertThatThrownBy(() -> service.eligibility(id))
                .hasMessageContaining("Recycling hold conflicts");
    }

    @Test
    void eligibilityRejectsOrganizationOwnedPublication() {
        UUID id = UUID.randomUUID();
        Publication publication = new Publication(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), PublicationType.RECYCLING);
        publication.setStatus(PublicationStatus.PUBLISHED);
        publication.bindRevision(1);
        when(publications.findById(id)).thenReturn(java.util.Optional.of(publication));
        RecyclingHoldService service = new RecyclingHoldService(publications, access, lifecycle, jdbc);

        assertThatThrownBy(() -> service.eligibility(id))
                .hasMessageContaining("Recycling hold conflicts");
    }
}
