package com.reboot.organization.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:organization-oidc;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.flyway.enabled=false", "organization.oidc.enabled=true"
})
@AutoConfigureMockMvc
class OrganizationOidcIntegrationTest {
    private static final KeyPair KEY = Jwts.SIG.RS256.keyPair().build();
    private static final String ISSUER = "https://qa.example.test/realms/reboot";
    private static final UUID OWNER_ID = UUID.randomUUID();
    private static final UUID OTHER_ID = UUID.randomUUID();
    private static final UUID INDIVIDUAL_ID = UUID.randomUUID();
    private static final String INDIVIDUAL = bearer("keycloak-individual", "reboot-api");
    private static final String OWNER = bearer("keycloak-owner", "reboot-api");
    private static final String OTHER = bearer("keycloak-other", "reboot-api");
    private static final String DENIED = bearer("disabled-user", "reboot-api");
    private static final String UNAVAILABLE = bearer("unavailable", "reboot-api");
    private static final AtomicBoolean FAIL_ONCE = new AtomicBoolean();
    private static final ConcurrentLinkedQueue<String> REQUEST_IDS = new ConcurrentLinkedQueue<>();
    private static final HttpServer IDENTITY = startIdentity();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired CircuitBreaker circuit;

    @BeforeEach
    void resetConnectionState() {
        circuit.reset();
        FAIL_ONCE.set(false);
        REQUEST_IDS.clear();
    }

    @DynamicPropertySource
    static void oidcSettings(DynamicPropertyRegistry registry) {
        registry.add("organization.oidc.issuer", () -> ISSUER);
        registry.add("organization.oidc.public-key", () -> Base64.getEncoder().encodeToString(KEY.getPublic().getEncoded()));
        registry.add("organization.oidc.identity-base-url", () -> "http://127.0.0.1:" + IDENTITY.getAddress().getPort());
    }

    @AfterAll
    static void stopIdentity() {
        IDENTITY.stop(0);
    }

    @Test
    void individualCannotCreateAnOrganization() throws Exception {
        mvc.perform(post("/api/v1/organizations").header("Authorization", INDIVIDUAL)
                        .contentType("application/json").content("""
                                {"name":"Individual attempt","organizationType":"NGO"}
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    void preservesRebootIdentityAndEnforcesOrganizationMembership() throws Exception {
        var result = mvc.perform(post("/api/v1/organizations").header("Authorization", OWNER)
                        .contentType("application/json").content("""
                                {"name":"QA Repair Network","organizationType":"NGO"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.createdByUserId").value(OWNER_ID.toString()))
                .andReturn();
        String id = json.readTree(result.getResponse().getContentAsString()).path("data").path("id").asText();
        mvc.perform(get("/api/v1/organizations/mine").header("Authorization", OWNER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].id").value(id));
        mvc.perform(get("/api/v1/organizations/{id}/members", id).header("Authorization", OWNER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].role").value("OWNER"));
        mvc.perform(patch("/api/v1/organizations/{id}", id).header("Authorization", OTHER)
                        .contentType("application/json").content("{\"description\":\"Denied edit\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectsWrongAudienceAndReportsIdentityOutages() throws Exception {
        mvc.perform(get("/api/v1/organizations/mine")
                        .header("Authorization", bearer("keycloak-owner", "other-api")))
                .andExpect(status().isUnauthorized());
        assertEquals(0, REQUEST_IDS.size());
        mvc.perform(get("/api/v1/organizations/mine").header("Authorization", UNAVAILABLE))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("IDENTITY_UNAVAILABLE"));
        assertEquals(3, REQUEST_IDS.size());
    }

    @Test
    void retriesTransientFailureAndForwardsTheSameRequestId() throws Exception {
        FAIL_ONCE.set(true);
        String requestId = UUID.randomUUID().toString();
        mvc.perform(get("/api/v1/organizations/mine").header("Authorization", OWNER)
                        .header("X-Request-Id", requestId))
                .andExpect(status().isOk());
        assertEquals(List.of(requestId, requestId), List.copyOf(REQUEST_IDS));
        assertEquals(1, circuit.getMetrics().getNumberOfSuccessfulCalls());
        assertEquals(0, circuit.getMetrics().getNumberOfFailedCalls());
    }

    @Test
    void ignoresAuthenticationRejectionsAndOpensAfterRepeatedOutages() throws Exception {
        mvc.perform(get("/api/v1/organizations/mine").header("Authorization", DENIED))
                .andExpect(status().isUnauthorized());
        assertEquals(1, REQUEST_IDS.size());
        assertEquals(0, circuit.getMetrics().getNumberOfBufferedCalls());

        for (int attempt = 0; attempt < 5; attempt++) {
            mvc.perform(get("/api/v1/organizations/mine").header("Authorization", UNAVAILABLE))
                    .andExpect(status().isServiceUnavailable());
        }
        assertEquals(CircuitBreaker.State.OPEN, circuit.getState());
        int callsBeforeShortCircuit = REQUEST_IDS.size();
        mvc.perform(get("/api/v1/organizations/mine").header("Authorization", OWNER))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("IDENTITY_UNAVAILABLE"));
        mvc.perform(get("/api/v1/organizations")).andExpect(status().isOk());
        assertEquals(callsBeforeShortCircuit, REQUEST_IDS.size());

        circuit.transitionToHalfOpenState();
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(get("/api/v1/organizations/mine").header("Authorization", OWNER))
                    .andExpect(status().isOk());
        }
        assertEquals(CircuitBreaker.State.CLOSED, circuit.getState());
    }

    private static HttpServer startIdentity() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/identity/me", exchange -> {
                try (exchange) {
                    String token = exchange.getRequestHeaders().getFirst("Authorization");
                    REQUEST_IDS.add(exchange.getRequestHeaders().getFirst("X-Request-Id"));
                    if (DENIED.equals(token)) {
                        exchange.sendResponseHeaders(401, -1);
                        return;
                    }
                    UUID userId = OWNER.equals(token) ? OWNER_ID : OTHER.equals(token) ? OTHER_ID
                            : INDIVIDUAL.equals(token) ? INDIVIDUAL_ID : null;
                    if (userId == null || FAIL_ONCE.getAndSet(false)) {
                        exchange.sendResponseHeaders(503, -1);
                        return;
                    }
                    byte[] body = """
                            {"data":{"id":"%s","email":"qa@example.test","status":"ACTIVE","roles":[],
                            "classificationStatus":"VERIFIED","accountCategory":"%s"}}
                            """.formatted(userId, INDIVIDUAL_ID.equals(userId) ? "INDIVIDUAL" : "ORGANIZATIONAL")
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static String bearer(String subject, String audience) {
        return "Bearer " + Jwts.builder().issuer(ISSUER).subject(subject)
                .audience().add(audience).and()
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(KEY.getPrivate(), Jwts.SIG.RS256).compact();
    }
}
