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
import org.springframework.jdbc.core.RowMapper;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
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

    @Test
    void exactAcquireReplayReturnsDurableHoldWithoutRelockingCurrentPublication() {
        RecyclingHoldService.Binding binding = binding();
        RecyclingHoldService.Proof durable = proof(binding, "HELD");
        when(jdbc.query(anyString(), anyRowMapper(), eq(binding.publicationId()), eq(binding.operationId())))
                .thenReturn(java.util.List.of(durable));
        RecyclingHoldService service = new RecyclingHoldService(publications, access, lifecycle, jdbc);

        RecyclingHoldService.Proof replay = service.apply(binding, RecyclingHoldService.Command.ACQUIRE);

        org.assertj.core.api.Assertions.assertThat(replay).isEqualTo(durable);
        org.mockito.Mockito.verifyNoInteractions(publications, lifecycle);
    }

    @Test
    void operationReuseWithDifferentBindingRemainsHoldMismatch() {
        RecyclingHoldService.Binding original = binding();
        RecyclingHoldService.Binding conflicting = new RecyclingHoldService.Binding(
                original.coordinationId(), original.publicationId(), original.deviceId(), original.operationId(),
                UUID.randomUUID(), original.ownershipRevision(), original.reservationId(),
                original.listingVersion(), original.consentAt());
        when(jdbc.query(anyString(), anyRowMapper(), eq(conflicting.publicationId()), eq(conflicting.operationId())))
                .thenReturn(java.util.List.of(proof(original, "HELD")));
        RecyclingHoldService service = new RecyclingHoldService(publications, access, lifecycle, jdbc);

        assertThatThrownBy(() -> service.apply(conflicting, RecyclingHoldService.Command.ACQUIRE))
                .hasMessageContaining("Recycling hold conflicts");
        org.mockito.Mockito.verifyNoInteractions(publications, lifecycle);
    }

    @Test
    void newAcquireStillValidatesCurrentPublication() {
        RecyclingHoldService.Binding binding = binding();
        Publication publication = new Publication(binding.deviceId(), binding.ownerUserId(), null, PublicationType.RECYCLING);
        publication.setStatus(PublicationStatus.CLOSED);
        publication.bindRevision(binding.ownershipRevision());
        when(jdbc.query(anyString(), anyRowMapper(), eq(binding.publicationId()), eq(binding.operationId())))
                .thenReturn(java.util.List.of(), java.util.List.of());
        when(publications.lockActive(binding.deviceId(), java.util.List.of(PublicationStatus.PUBLISHED)))
                .thenReturn(java.util.Optional.of(publication));
        RecyclingHoldService service = new RecyclingHoldService(publications, access, lifecycle, jdbc);

        assertThatThrownBy(() -> service.apply(binding, RecyclingHoldService.Command.ACQUIRE))
                .hasMessageContaining("Recycling hold conflicts");
    }

    @SuppressWarnings("unchecked")
    private static RowMapper<RecyclingHoldService.Proof> anyRowMapper() {
        return (RowMapper<RecyclingHoldService.Proof>) any(RowMapper.class);
    }

    private static RecyclingHoldService.Binding binding() {
        return new RecyclingHoldService.Binding(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), 3, UUID.randomUUID(), 7,
                Instant.parse("2026-01-02T03:04:05Z"));
    }

    private static RecyclingHoldService.Proof proof(RecyclingHoldService.Binding binding, String state) {
        return new RecyclingHoldService.Proof(binding, state, Instant.parse("2026-01-02T03:04:06Z"));
    }
}
