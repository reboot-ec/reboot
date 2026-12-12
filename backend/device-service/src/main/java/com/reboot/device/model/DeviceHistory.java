package com.reboot.device.model;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapsId;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "device_history")
public class DeviceHistory implements Persistable<DeviceHistoryId> {

    @EmbeddedId
    private DeviceHistoryId id;

    @MapsId("deviceId")
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "device_id", nullable = false, updatable = false)
    private Device device;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, updatable = false)
    private DeviceChangeType changeType;

    @Column(nullable = false, updatable = false)
    private UUID actorUserId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb", updatable = false)
    private JsonNode changedFields;

    @Column(nullable = false, updatable = false)
    private OffsetDateTime occurredAt;

    @Transient
    private boolean newEntry = true;

    protected DeviceHistory() {
    }

    public DeviceHistory(Device device, DeviceChangeType changeType, UUID actorUserId,
                         JsonNode changedFields, OffsetDateTime occurredAt) {
        this.id = new DeviceHistoryId(device.getId(), device.getVersion());
        this.device = device;
        this.changeType = changeType;
        this.actorUserId = Objects.requireNonNull(actorUserId, "actorUserId must not be null");
        this.changedFields = changedFields;
        this.occurredAt = occurredAt;
    }

    @Override
    public DeviceHistoryId getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return newEntry;
    }

    @PostLoad
    @PostPersist
    private void markPersisted() {
        newEntry = false;
    }

    public DeviceChangeType getChangeType() {
        return changeType;
    }

    public UUID getActorUserId() {
        return actorUserId;
    }

    public JsonNode getChangedFields() {
        return changedFields;
    }

    public OffsetDateTime getOccurredAt() {
        return occurredAt;
    }
}
