package com.reboot.device.model;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

@Embeddable
public class DeviceHistoryId implements Serializable {

    @Column(nullable = false)
    private UUID deviceId;

    @Column(nullable = false)
    private Long deviceVersion;

    protected DeviceHistoryId() {
    }

    public DeviceHistoryId(UUID deviceId, Long deviceVersion) {
        this.deviceId = deviceId;
        this.deviceVersion = deviceVersion;
    }

    public UUID getDeviceId() {
        return deviceId;
    }

    public Long getDeviceVersion() {
        return deviceVersion;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DeviceHistoryId that
                && Objects.equals(deviceId, that.deviceId)
                && Objects.equals(deviceVersion, that.deviceVersion);
    }

    @Override
    public int hashCode() {
        return Objects.hash(deviceId, deviceVersion);
    }
}
