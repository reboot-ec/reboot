package com.reboot.publication.service;

import com.reboot.publication.exception.PublicationApiException;
import com.reboot.publication.config.PublicationPrincipal;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PublicationAccessClientTest {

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
            var access = client("http://127.0.0.1:" + server.getAddress().getPort(), "", "", false);
            var failure = assertThrows(PublicationApiException.class, () -> access.profile("sample"));
            assertEquals(List.of("PENDING", "CONFLICT").contains(state) ? 403 : 503, failure.getStatus().value());
        } finally {
            server.stop(0);
        }
    }

    private PublicationAccessClient client(String identity, String organization, String device, boolean docker) {
        return new PublicationAccessClient(identity, organization, device, docker, 1000, 2000, 1000, 2000, 1000, 2000);
    }

    @Test
    void missingContextIsForbiddenAndMissingDependencyIsUnavailable() {
        SecurityContextHolder.clearContext();
        var access = client("", "", "", false);
        var forbidden = assertThrows(PublicationApiException.class,
                () -> access.requireMembership(UUID.randomUUID(), UUID.randomUUID(), false));
        assertEquals(403, forbidden.getStatus().value());
        assertEquals(503, assertThrows(PublicationApiException.class, () -> access.profile("sample")).getStatus().value());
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
            var access = client("", "http://127.0.0.1:" + server.getAddress().getPort(), "", false);
            var principal = new PublicationPrincipal(actor, "ORGANIZATIONAL");
            var credentials = Jwt.withTokenValue("sample").header("alg", "RS256").subject("actor").build();
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(principal, credentials, List.of()));
            assertEquals(403, assertThrows(PublicationApiException.class,
                    () -> access.requireMembership(organization, UUID.randomUUID(), false)).getStatus().value());
            var failure = assertThrows(PublicationApiException.class,
                    () -> access.requireMembership(organization, actor, false));
            assertEquals(401, failure.getStatus().value());
            assertEquals("membership-check", requestId.get());
        } finally {
            SecurityContextHolder.clearContext();
            server.stop(0);
        }
    }

    @Test
    void acceptsHttpsAndLoopbackWithoutDocker() {
        client("https://identity.example", "http://localhost:8082", "http://127.0.0.1:8083", false);
    }

    @Test
    void dockerOriginsRequireExplicitOptIn() {
        assertThrows(IllegalArgumentException.class, () ->
                client("http://identity-service:8081", "http://organization-service:8082", "http://device-service:8083", false));
        client("http://identity-service:8081", "http://organization-service:8082", "http://device-service:8083", true);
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
                client(url, "", "", true));
    }
}
