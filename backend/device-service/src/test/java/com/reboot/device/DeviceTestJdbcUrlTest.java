package com.reboot.device;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class DeviceTestJdbcUrlTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "jdbc:postgresql://127.0.0.1:15434/device_test_db?sslmode=disable",
            "jdbc:postgresql://localhost:15434/device_test_db",
            "jdbc:postgresql://localhost:15434/device_test_db?stringtype=unspecified&sslmode=disable&ApplicationName=Device%20IT"
    })
    void acceptsLocalEndpointsWithOptionalConnectionParameters(String url) {
        assertThat(DeviceTestJdbcUrl.isLocal(url)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "jdbc:postgresql://database.example:5432/device_test_db",
            "jdbc:postgresql://localhost:15434,other.example:5432/device_test_db",
            "jdbc:postgresql://localhost:5434/identity_db",
            "jdbc:postgresql://localhost:65536/device_test_db",
            "jdbc:postgresql://user@localhost:15434/device_test_db",
            "jdbc:postgresql://localhost:15434/device_test_db?sslmode=disable&PGHOST=other.example",
            "jdbc:postgresql://localhost:15434/device_test_db?service=remote",
            "jdbc:postgresql://localhost:15434/device_test_db?socketFactory=custom.SocketFactory",
            "jdbc:postgresql://localhost:15434/device_test_db?sslmode=disable#fragment",
            "jdbc:postgresql://localhost:15434/device_test_db?ApplicationName=%",
            "jdbc:postgresql://localhost:15434/device_db"
    })
    void rejectsInvalidOrNonLocalConfigurations(String url) {
        assertThat(DeviceTestJdbcUrl.isLocal(url)).isFalse();
    }
}
