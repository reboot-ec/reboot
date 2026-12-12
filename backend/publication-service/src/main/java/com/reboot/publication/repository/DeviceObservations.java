package com.reboot.publication.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class DeviceObservations {
    private final JdbcTemplate jdbc;

    public DeviceObservations(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Serialize REST snapshots and events even before the first publication exists.
    public boolean observe(UUID id, long version, boolean archived, boolean snapshot) {
        return jdbc.update("""
                INSERT INTO device_observations AS current_device VALUES (?, ?, ?)
                ON CONFLICT (device_id) DO UPDATE
                SET device_version = excluded.device_version, archived = excluded.archived
                WHERE NOT current_device.archived AND
                    (excluded.device_version > current_device.device_version OR
                     (? AND excluded.device_version = current_device.device_version))
                """, id, version, archived, snapshot) == 1;
    }

    public boolean firstDelivery(UUID eventId, String type) {
        return jdbc.update("""
                INSERT INTO consumed_events(event_id, event_type) VALUES (?, ?)
                ON CONFLICT (event_id) DO NOTHING
                """, eventId, type) == 1;
    }
}
