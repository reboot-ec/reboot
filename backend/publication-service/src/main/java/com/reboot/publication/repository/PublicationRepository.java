package com.reboot.publication.repository;

import com.reboot.publication.model.Publication;
import com.reboot.publication.model.PublicationStatus;
import com.reboot.publication.model.PublicationType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface PublicationRepository extends JpaRepository<Publication, UUID> {

    @Query(value = """
            select exists(select 1 from donation_holds
                where device_id=:device and ownership_revision=:revision and state='CLOSED')
            """, nativeQuery = true)
    boolean closedRevision(@Param("device") UUID device, @Param("revision") long revision);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Publication p where p.deviceId = :id and p.status in :statuses")
    java.util.Optional<Publication> lockActive(@Param("id") UUID id,
                                               @Param("statuses") List<PublicationStatus> statuses);

    @Query("""
            select p from Publication p
            where p.status = com.reboot.publication.model.PublicationStatus.PUBLISHED
              and p.heldAttempt is null
              and (:type is null or p.publicationType = :type)
              and (:category is null or lower(p.category) like lower(concat('%', cast(:category as string), '%')))
              and (:location is null or lower(p.location) like lower(concat('%', cast(:location as string), '%')))
            """)
    Page<Publication> findPublications(@Param("type") PublicationType type,
                                       @Param("category") String category,
                                       @Param("location") String location,
                                       Pageable pageable);

    @Query("""
            select p from Publication p
            where p.ownerUserId = :ownerUserId
              and p.ownerOrganizationId is null
              and (:status is null or p.status = :status)
              and (:type is null or p.publicationType = :type)
            """)
    Page<Publication> findOwnedByUser(@Param("ownerUserId") UUID ownerUserId,
                                      @Param("status") PublicationStatus status,
                                      @Param("type") PublicationType type,
                                      Pageable pageable);
    @Query("""
            select p from Publication p where p.ownerOrganizationId = :organizationId
              and (:status is null or p.status = :status)
              and (:type is null or p.publicationType = :type)
            """)
    Page<Publication> findOwnedByOrganization(@Param("organizationId") UUID organizationId,
            @Param("status") PublicationStatus status, @Param("type") PublicationType type, Pageable pageable);
}
