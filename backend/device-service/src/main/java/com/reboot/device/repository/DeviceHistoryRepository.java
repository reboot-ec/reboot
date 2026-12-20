package com.reboot.device.repository;

import com.reboot.device.model.DeviceHistory;
import com.reboot.device.model.DeviceHistoryId;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.UUID;

public interface DeviceHistoryRepository extends JpaRepository<DeviceHistory, DeviceHistoryId> {

    @Query("""
            select h from DeviceHistory h
            where h.id.deviceId = :deviceId and h.device.ownerUserId = :ownerUserId
            order by h.id.deviceVersion desc
            """)
    Page<DeviceHistory> findPersonalHistory(UUID deviceId, UUID ownerUserId, Pageable page);

    @Query("""
            select h from DeviceHistory h
            where h.id.deviceId = :deviceId and h.device.ownerOrganizationId = :ownerOrganizationId
            order by h.id.deviceVersion desc
            """)
    Page<DeviceHistory> findOrganizationHistory(UUID deviceId, UUID ownerOrganizationId, Pageable page);
}
