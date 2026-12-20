package com.reboot.publication.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertThrows;

class PublicationAccessClientTest {

    @Test
    void acceptsHttpsAndLoopbackWithoutDocker() {
        new PublicationAccessClient("https://identity.example", "http://localhost:8082", "http://127.0.0.1:8083", false);
    }

    @Test
    void dockerOriginsRequireExplicitOptIn() {
        assertThrows(IllegalArgumentException.class, () ->
                new PublicationAccessClient("http://identity-service:8081", "http://organization-service:8082", "http://device-service:8083", false));
        new PublicationAccessClient("http://identity-service:8081", "http://organization-service:8082", "http://device-service:8083", true);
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
                new PublicationAccessClient(url, "", "", true));
    }
}
