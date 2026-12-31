package com.reboot.device.repository;

import com.reboot.device.model.Device;
import com.reboot.device.model.DeviceCondition;
import com.reboot.device.model.DeviceStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;
import java.util.UUID;

public interface DeviceRepository extends JpaRepository<Device, UUID> {

    @Query(value = "SELECT * FROM devices WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<Device> lockById(UUID id);

    @Query(value = "SELECT EXISTS (SELECT 1 FROM device_reservations WHERE device_id = :id AND state = 'ACTIVE')",
            nativeQuery = true)
    boolean reserved(UUID id);

    @Query("select d from Device d where d.id = :id and d.ownerUserId = :ownerUserId")
    Optional<Device> findByIdAndOwnerUserId(UUID id, UUID ownerUserId);

    @Query("select d from Device d where d.id = :id and d.ownerOrganizationId = :ownerOrganizationId")
    Optional<Device> findByIdAndOwnerOrganizationId(UUID id, UUID ownerOrganizationId);

    @Query("""
            select d from Device d
            where d.ownerUserId = :ownerUserId and d.ownerUserId is not null
              and d.status = :status and (cast(:condition as String) is null or d.condition = :condition)
            order by d.createdAt desc, d.id desc
            """)
    Page<Device> findPersonalDevices(UUID ownerUserId, DeviceStatus status, DeviceCondition condition, Pageable page);

    @Query("""
            select d from Device d
            where d.ownerOrganizationId = :ownerOrganizationId and d.ownerOrganizationId is not null
              and d.status = :status and (cast(:condition as String) is null or d.condition = :condition)
            order by d.createdAt desc, d.id desc
            """)
    Page<Device> findOrganizationDevices(UUID ownerOrganizationId, DeviceStatus status,
                                         DeviceCondition condition, Pageable page);
}
