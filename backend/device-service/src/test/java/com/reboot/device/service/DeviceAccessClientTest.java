package com.reboot.device.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertThrows;

class DeviceAccessClientTest {

    @Test
    void acceptsHttpsAndLoopbackWithoutDocker() {
        new DeviceAccessClient("https://identity.example", "http://localhost:8082", false);
    }

    @Test
    void dockerOriginsRequireExplicitOptIn() {
        assertThrows(IllegalArgumentException.class, () ->
                new DeviceAccessClient("http://identity-service:8081", "http://organization-service:8082", false));
        new DeviceAccessClient("http://identity-service:8081", "http://organization-service:8082", true);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://other.example", "http://organization-service:8082", "http://identity-service:8082",
            "http://identity-service.example:8081", "http://identity-service:8081/path",
            "https://user@identity.example", "https://identity.example?query", "https://identity.example#fragment",
            "https://identity.example/path", "ftp://localhost"
    })
    void rejectsUnapprovedIdentityOriginsEvenInDocker(String url) {
        assertThrows(IllegalArgumentException.class, () ->
                new DeviceAccessClient(url, "", true));
    }
}
