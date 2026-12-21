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
    private static final UUID PERSONAL = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID MEMBER = UUID.randomUUID();
    private static final UUID REVOKED = UUID.randomUUID();
    private static final UUID OTHER_ORG = UUID.randomUUID();
    private static final UUID OTHER_OWNER = UUID.randomUUID();
    private static final UUID SLOW_USER = UUID.randomUUID();
    private static final UUID SLOW_ORG = UUID.randomUUID();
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
        var created = request(HttpMethod.POST, DEVICES, PERSONAL, "{\"deviceType\":\"Laptop\"}");
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID id = id(created);
        String path = DEVICES + "/" + id;
        try {
            assertThat(request(HttpMethod.GET, path, PERSONAL, null).getStatusCode()).isEqualTo(HttpStatus.OK);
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
            String check = path + "/publication-access";
            assertError(request(HttpMethod.GET, check, ADMIN, null), 403, "FORBIDDEN");
            assertError(request(HttpMethod.GET, check + scope, MEMBER, null), 403, "FORBIDDEN");
            assertThat(request(HttpMethod.GET, check + scope, ADMIN, null).getStatusCode()).isEqualTo(HttpStatus.OK);
            var listed = request(HttpMethod.GET, DEVICES + scope, MEMBER, null);
            assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(listed.getBody().path("data").path("items").get(0).path("id").asText())
                    .isEqualTo(id.toString());
            assertThat(request(HttpMethod.GET, path, REVOKED, null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(list(OTHER_OWNER, "?organizationId=" + OTHER_ORG).path("items").size()).isZero();
            assertError(request(HttpMethod.GET, DEVICES + scope, OTHER_OWNER, null), 403, "FORBIDDEN");
            assertError(request(HttpMethod.GET, path + "/history", OTHER_OWNER, null), 403, "FORBIDDEN");
            assertError(request(HttpMethod.PATCH, path + "?organizationId=" + OTHER_ORG, OTHER_OWNER,
                    "{\"brand\":\"Foreign\"}"), 403, "FORBIDDEN");
            assertError(request(HttpMethod.POST, path + "/archive", OTHER_OWNER, null), 403, "FORBIDDEN");
            assertThat(request(HttpMethod.GET, path, ADMIN, null).getBody().at("/data/version").asInt(-1)).isZero();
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

    @Test
    void lifecycleFiltersAndHistoryRespectOwnerAndSerialPrivacy() throws Exception {
        UUID owner = UUID.randomUUID();
        var ids = new java.util.ArrayList<UUID>();
        try {
            for (int i = 0; i < 3; i++) {
                var created = request(HttpMethod.POST, DEVICES, owner,
                        "{\"deviceType\":\"Laptop\",\"serialNumber\":\"hidden-52\"}");
                assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
                ids.add(id(created));
                assertThat(created.getBody().toString()).doesNotContain("serialNumber", "hidden-52");
                assertThat(created.getBody().at("/meta/requestId").asText()).isNotBlank();
            }
            String path = DEVICES + "/" + ids.get(0);
            String condition = "{\"condition\":\"DAMAGED\"}";
            for (int i = 0; i < 2; i++) {
                var changed = request(HttpMethod.PATCH, path + "/condition", owner, condition);
                assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
                assertThat(changed.getBody().at("/data/version").asLong(-1)).isOne();
            }
            assertThat(list(owner, "?condition=DAMAGED").at("/items/0/id").asText()).isEqualTo(ids.get(0).toString());
            assertThat(list(PERSONAL, "").path("items").isEmpty()).isTrue();
            var archived = request(HttpMethod.POST, path + "/archive", owner, null);
            assertThat(archived.getBody().at("/data/status").asText()).isEqualTo("ARCHIVED");
            assertError(request(HttpMethod.POST, path + "/archive", owner, null), 409, "DEVICE_ARCHIVED");
            assertError(request(HttpMethod.PATCH, path + "/condition", owner, condition), 409, "DEVICE_ARCHIVED");
            assertThat(list(owner, "?condition=DAMAGED").path("totalElements").asInt(-1)).isZero();
            assertThat(list(owner, "?status=ARCHIVED&condition=DAMAGED").at("/items/0/id").asText())
                    .isEqualTo(ids.get(0).toString());
            var pages = new java.util.ArrayList<UUID>();
            for (int page = 0; page < 2; page++) {
                var data = list(owner, "?pageSize=1&page=" + page);
                assertThat(data.path("page").asInt(-1)).isEqualTo(page);
                assertThat(data.path("totalPages").asInt()).isEqualTo(2);
                assertThat(data.path("items").size()).isOne();
                pages.add(UUID.fromString(data.at("/items/0/id").asText()));
            }
            assertThat(pages).containsExactlyInAnyOrder(ids.get(1), ids.get(2));
            var history = request(HttpMethod.GET, path + "/history", owner, null).getBody();
            assertThat(history.toString()).doesNotContain("hidden-52");
            assertThat(history.at("/data/items").findValuesAsText("changeType"))
                    .containsExactly("STATUS_CHANGED", "CONDITION_CHANGED", "CREATED");
            assertThat(history.at("/data/items").findValuesAsText("deviceVersion")).containsExactly("2", "1", "0");
            assertThat(jdbc.queryForList("""
                    SELECT topic FROM device_outbox WHERE device_id = ?
                    ORDER BY coalesce((payload->'data'->>'deviceVersion')::bigint, 0)
                    """, String.class, ids.get(0))).containsExactly(
                    "device.registered.v1", "device.condition-updated.v1", "device.archived.v1");
        } finally {
            ids.forEach(this::clean);
        }
    }

    private JsonNode list(UUID actor, String query) throws Exception {
        var result = request(HttpMethod.GET, DEVICES + query, actor, null);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(result.getBody().toString()).doesNotContain("serialNumber", "hidden-52");
        return result.getBody().path("data");
    }

    @Test
    void rejectsInvalidParametersAndSqlFragmentsWithoutLeakingDetails() throws Exception {
        assertError(request(HttpMethod.GET, DEVICES + "?pageSize=101", ADMIN, null), 422, "VALIDATION_FAILED");
        assertError(request(HttpMethod.GET, DEVICES + "?page=-1", ADMIN, null), 422, "VALIDATION_FAILED");
        assertError(request(HttpMethod.GET, DEVICES + "?status=' OR 'private52'='1", ADMIN, null),
                400, "INVALID_PARAMETER");
        assertError(request(HttpMethod.GET, DEVICES + "/" + UUID.randomUUID(), ADMIN, null), 404, "NOT_FOUND");
        assertError(request(HttpMethod.POST, DEVICES, PERSONAL, "{\"deviceType\":\"  \"}"), 422, "VALIDATION_FAILED");
        String literal = "private52' OR '1'='1";
        var created = request(HttpMethod.POST, DEVICES, PERSONAL, "{\"deviceType\":\"" + literal + "\"}");
        UUID device = id(created);
        try {
            var result = request(HttpMethod.GET, DEVICES + "/" + device, PERSONAL, null);
            assertThat(result.getBody().at("/data/deviceType").asText()).isEqualTo(literal);
            assertError(request(HttpMethod.GET, DEVICES + "/" + device, MEMBER, null), 403, "FORBIDDEN");
        } finally {
            clean(device);
        }
    }

    private void assertError(ResponseEntity<JsonNode> response, int status, String code) {
        assertThat(response.getStatusCode().value()).isEqualTo(status);
        var error = response.getBody().path("error");
        assertThat(error.path("code").asText()).isEqualTo(code);
        assertThat(error.path("requestId").asText()).isNotBlank();
        assertThat(error.toString()).doesNotContain("private52", "SQLException", "jdbc:", "org.postgresql");
    }

    @Test
    void untrustedOriginCannotPreflightAuthenticatedWrites() {
        var headers = new HttpHeaders();
        headers.setOrigin("https://untrusted.example.test");
        headers.setAccessControlRequestMethod(HttpMethod.POST);
        headers.setAccessControlRequestHeaders(java.util.List.of("Authorization", "Content-Type"));
        var result = http.exchange(DEVICES, HttpMethod.OPTIONS, new HttpEntity<>(headers), String.class);
        assertThat(result.getStatusCode().is4xxClientError()).isTrue();
        assertThat(result.getHeaders().getAccessControlAllowOrigin()).isNull();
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

    @Test
    @org.junit.jupiter.api.Timeout(15)
    void dependencyTimeoutsFailClosedAndSubsequentRequestsRecover() throws Exception {
        String body = "{\"deviceType\":\"Laptop\"}";
        assertError(request(HttpMethod.POST, DEVICES, SLOW_USER, body), 503, "DEPENDENCY_UNAVAILABLE");
        assertError(request(HttpMethod.POST, DEVICES + "?organizationId=" + SLOW_ORG, ADMIN, body),
                503, "DEPENDENCY_UNAVAILABLE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM devices WHERE owner_user_id=? OR owner_organization_id=?",
                Integer.class, SLOW_USER, SLOW_ORG)).isZero();
        assertThat(list(ADMIN, "?organizationId=" + ORG).path("totalElements").asInt(-1)).isZero();
    }

    private static void delay(HttpExchange exchange) {
        try {
            Thread.sleep(2600);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            exchange.close();
        }
    }

    private static HttpServer upstream() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/identity/me", exchange -> {
                try {
                    String bearer = exchange.getRequestHeaders().getFirst("Authorization");
                    UUID actor = UUID.fromString(SignedJWT.parse(bearer.substring(7)).getJWTClaimsSet().getSubject());
                    if (SLOW_USER.equals(actor)) {
                        delay(exchange);
                        return;
                    }
                    respond(exchange, """
                            {"data":{"id":"%s","email":"device@example.test","status":"ACTIVE","roles":["USER"],
                             "classificationStatus":"VERIFIED","accountCategory":"%s"},
                             "meta":{"requestId":"upstream"}}
                            """.formatted(actor, java.util.Set.of(ADMIN, MEMBER, REVOKED, OTHER_OWNER).contains(actor)
                                    ? "ORGANIZATIONAL" : "INDIVIDUAL"));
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
            server.createContext("/api/v1/organizations/" + SLOW_ORG + "/members", DeviceControllerIT::delay);
            server.createContext("/api/v1/organizations/" + OTHER_ORG + "/members", exchange -> respond(exchange, """
                    {"data":[{"organizationId":"%s","userId":"%s","role":"OWNER","status":"ACTIVE"}]}
                    """.formatted(OTHER_ORG, OTHER_OWNER)));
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
