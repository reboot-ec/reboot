package com.reboot.device.service;

import com.reboot.device.exception.DeviceApiException;
import com.reboot.device.config.DevicePrincipal;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DeviceAccessClientTest {

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "CONFLICT", "VERIFIED", "OUTAGE"})
    void rejectsUnusableIdentityEvidence(String state) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/identity/me", exchange -> {
            var body = """
                    {"data":{"id":"%s","email":"actor@example.test","status":"ACTIVE",
                    "roles":["USER"],"classificationStatus":"%s","accountCategory":null}}
                    """.formatted(UUID.randomUUID(), state).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (exchange) {
                if ("OUTAGE".equals(state)) {
                    exchange.sendResponseHeaders(503, -1);
                } else {
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            }
        });
        server.start();
        try {
            var access = client("http://127.0.0.1:" + server.getAddress().getPort(), "", false);
            var failure = assertThrows(DeviceApiException.class, () -> access.profile("sample"));
            assertEquals(List.of("PENDING", "CONFLICT").contains(state) ? 403 : 503, failure.getStatus().value());
        } finally {
            server.stop(0);
        }
    }

    private DeviceAccessClient client(String identity, String organization, boolean docker) {
        return new DeviceAccessClient(identity, organization, docker, 1000, 2000, 1000, 2000);
    }

    @Test
    void missingContextIsForbiddenAndMissingDependencyIsUnavailable() {
        SecurityContextHolder.clearContext();
        var access = client("", "", false);
        var forbidden = assertThrows(DeviceApiException.class,
                () -> access.requireMembership(UUID.randomUUID(), UUID.randomUUID(), false));
        assertEquals(403, forbidden.getStatus().value());
        assertEquals(503, assertThrows(DeviceApiException.class, () -> access.profile("sample")).getStatus().value());
    }

    @Test
    void organizationUnauthorizedPreservesLocalStatusAndCorrelation() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var organization = UUID.randomUUID();
        var actor = UUID.randomUUID();
        var requestId = new AtomicReference<String>();
        server.createContext("/api/v1/organizations/" + organization + "/members", exchange -> {
            requestId.set(exchange.getRequestHeaders().getFirst("X-Request-Id"));
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        server.start();
        try (var ignored = MDC.putCloseable("requestId", "membership-check")) {
            var access = client("", "http://127.0.0.1:" + server.getAddress().getPort(), false);
            var principal = new DevicePrincipal(actor, "actor@example.test", "ORGANIZATIONAL");
            var credentials = "sample";
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(principal, credentials, List.of()));
            assertEquals(403, assertThrows(DeviceApiException.class,
                    () -> access.requireMembership(organization, UUID.randomUUID(), false)).getStatus().value());
            var failure = assertThrows(DeviceApiException.class,
                    () -> access.requireMembership(organization, actor, false));
            assertEquals(503, failure.getStatus().value());
            assertEquals("membership-check", requestId.get());
        } finally {
            SecurityContextHolder.clearContext();
            server.stop(0);
        }
    }

    @Test
    void acceptsHttpsAndLoopbackWithoutDocker() {
        client("https://identity.example", "http://localhost:8082", false);
    }

    @Test
    void dockerOriginsRequireExplicitOptIn() {
        assertThrows(IllegalArgumentException.class, () ->
                client("http://identity-service:8081", "http://organization-service:8082", false));
        client("http://identity-service:8081", "http://organization-service:8082", true);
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
                client(url, "", true));
    }
}
