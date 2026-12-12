package com.reboot.device;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"device.outbox.enabled=false", "device.jwt.secret=" + DeviceControllerIT.SECRET})
class DeviceControllerIT {

    static final String SECRET = "device-controller-it-key-32-bytes";
    private static final String DEVICES = "/api/v1/devices";
    private static final UUID ORG = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID MEMBER = UUID.randomUUID();
    private static final UUID REVOKED = UUID.randomUUID();
    private static final HttpServer UPSTREAM = upstream();

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        DevicePersistenceIT.localPostgres(registry);
        String baseUrl = "http://127.0.0.1:" + UPSTREAM.getAddress().getPort();
        registry.add("device.identity-url", () -> baseUrl);
        registry.add("device.organization-url", () -> baseUrl);
    }

    @BeforeEach
    void allowPatchRequests() {
        http.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
    }

    @Test
    void personalOwnerCanReadWhileAnotherAuthenticatedUserIsDeniedOnEveryIdRoute() throws Exception {
        var created = request(HttpMethod.POST, DEVICES, ADMIN, "{\"deviceType\":\"Laptop\"}");
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID id = id(created);
        String path = DEVICES + "/" + id;
        try {
            assertThat(request(HttpMethod.GET, path, ADMIN, null).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(request(HttpMethod.GET, path, MEMBER, null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(request(HttpMethod.GET, path + "/history", MEMBER, null).getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(request(HttpMethod.PATCH, path, MEMBER, "{\"brand\":\"Foreign\"}").getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(request(HttpMethod.PATCH, path + "/condition", MEMBER, "{\"condition\":\"DAMAGED\"}")
                    .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(request(HttpMethod.POST, path + "/archive", MEMBER, null).getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(outboxCount(id)).isEqualTo(1);
            assertThat(http.getForEntity(path, JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        } finally {
            clean(id);
        }
    }

    @Test
    void organizationReadsRequireActiveMembershipAndWritesRequireAnElevatedRole() throws Exception {
        String scope = "?organizationId=" + ORG;
        var created = request(HttpMethod.POST, DEVICES + scope, ADMIN, "{\"deviceType\":\"Monitor\"}");
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID id = id(created);
        String path = DEVICES + "/" + id;
        try {
            assertThat(request(HttpMethod.GET, path, MEMBER, null).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(request(HttpMethod.GET, path + "/history", MEMBER, null).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
            var listed = request(HttpMethod.GET, DEVICES + scope, MEMBER, null);
            assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(listed.getBody().path("data").path("items").get(0).path("id").asText())
                    .isEqualTo(id.toString());
            assertThat(request(HttpMethod.GET, path, REVOKED, null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(request(HttpMethod.PATCH, path, MEMBER, "{\"brand\":\"Rejected\"}").getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(request(HttpMethod.POST, DEVICES + scope, MEMBER, "{\"deviceType\":\"Forbidden\"}")
                    .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(request(HttpMethod.PATCH, path, ADMIN, "{\"brand\":\"Authorized\"}").getStatusCode())
                    .isEqualTo(HttpStatus.OK);
            assertThat(outboxCount(id)).isEqualTo(1);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM devices WHERE owner_organization_id = ?
                    """, Integer.class, ORG)).isEqualTo(1);
        } finally {
            clean(id);
        }
    }

    private ResponseEntity<JsonNode> request(HttpMethod method, String path, UUID actor, String body) throws Exception {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token(actor));
        headers.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private static UUID id(ResponseEntity<JsonNode> response) {
        return UUID.fromString(response.getBody().path("data").path("id").asText());
    }

    private int outboxCount(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM device_outbox WHERE device_id = ?", Integer.class, id);
    }

    private void clean(UUID id) {
        jdbc.update("DELETE FROM device_outbox WHERE device_id = ?", id);
        jdbc.update("DELETE FROM device_history WHERE device_id = ?", id);
        jdbc.update("DELETE FROM devices WHERE id = ?", id);
    }

    private static String token(UUID actor) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject(actor.toString())
                .expirationTime(Date.from(Instant.now().plusSeconds(60))).build();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(SECRET));
        return jwt.serialize();
    }

    private static HttpServer upstream() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/identity/me", exchange -> {
                try {
                    String bearer = exchange.getRequestHeaders().getFirst("Authorization");
                    UUID actor = UUID.fromString(SignedJWT.parse(bearer.substring(7)).getJWTClaimsSet().getSubject());
                    respond(exchange, """
                            {"data":{"id":"%s","email":"device@example.test","status":"ACTIVE","roles":["USER"]},
                             "meta":{"requestId":"upstream"}}
                            """.formatted(actor));
                } catch (java.text.ParseException exception) {
                    exchange.sendResponseHeaders(401, -1);
                    exchange.close();
                }
            });
            server.createContext("/api/v1/organizations/" + ORG + "/members", exchange -> respond(exchange, """
                    {"data":[
                        {"organizationId":"%1$s","userId":"%2$s","role":"ADMIN","status":"ACTIVE"},
                        {"organizationId":"%1$s","userId":"%3$s","role":"MEMBER","status":"ACTIVE"},
                        {"organizationId":"%1$s","userId":"%4$s","role":"ADMIN","status":"REVOKED"}
                    ]}
                    """.formatted(ORG, ADMIN, MEMBER, REVOKED)));
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot start test HTTP dependencies.", exception);
        }
    }

    private static void respond(HttpExchange exchange, String content) throws IOException {
        byte[] response = content.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        try (var body = exchange.getResponseBody()) {
            body.write(response);
        }
    }
}
