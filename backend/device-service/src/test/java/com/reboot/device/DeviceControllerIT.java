package com.reboot.device;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.client.RestTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ExpectedCount;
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
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"device.outbox.enabled=false", "device.jwt.secret=" + DeviceControllerIT.SECRET,
                "reservation.issuer=https://issuer.test", "reservation.jwks-uri=https://issuer.test/keys",
                "reservation.audience=reboot-device", "reservation.subject=repair-service", "reservation.client-id=repair",
                "reservation.donation.subject=donation-service", "donation.enabled=true",
                "reservation.publication.subject=publication-service"})
class DeviceControllerIT {

    static final String SECRET = "device-controller-it-key-32-bytes";
    private static final String DEVICES = "/api/v1/devices";
    private static final UUID ORG = UUID.randomUUID();
    private static final UUID PERSONAL = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID INSTITUTION_OWNER = UUID.randomUUID();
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

    @Autowired
    private RSAKey workloadKey;

    @TestConfiguration
    static class ReservationKeys {
        @Bean
        RSAKey signingKey() throws Exception {
            return new RSAKeyGenerator(2048).keyID("fixture").generate();
        }

        @Bean
        RestTemplateCustomizer mockKeys(RSAKey key) {
            return template -> MockRestServiceServer.bindTo(template).build()
                    .expect(ExpectedCount.manyTimes(), requestTo("https://issuer.test/keys"))
                    .andRespond(withSuccess("{\"keys\":[" + key.toPublicJWK() + "]}", MediaType.APPLICATION_JSON));
        }
    }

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

    private static final UUID RECLASSIFIED = UUID.randomUUID();
    private static volatile boolean organizational;

    private UUID laptop(UUID owner) throws Exception {
        var response = request(HttpMethod.POST, DEVICES, owner, "{\"deviceType\":\"Laptop\"}");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return id(response);
    }

    private String reservation(UUID device, UUID requester) {
        return "/api/v1/internal/devices/" + device + "/reservations/" + UUID.randomUUID()
                + "?purpose=REPAIR&operationId=" + UUID.randomUUID() + "&requesterId=" + requester;
    }

    private ResponseEntity<JsonNode> repair(HttpMethod method, String path, UUID requester) throws Exception {
        return workload(method, path, requester, "repair", "device:reserve:repair");
    }

    private ResponseEntity<JsonNode> workload(HttpMethod method, String path, UUID requester,
                                              String client, String scope) throws Exception {
        return workload(method, path, requester, "reboot-device", "repair-service", client, scope);
    }

    private ResponseEntity<JsonNode> workload(HttpMethod method, String path, UUID requester,
            String audience, String subject, String client, String scope) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer("https://issuer.test").audience(audience)
                .subject(subject).claim("azp", client).claim("scope", scope)
                .issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(120))).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("fixture").build(), claims);
        jwt.sign(new RSASSASigner(workloadKey));
        var headers = new HttpHeaders();
        headers.setBearerAuth(jwt.serialize());
        if (requester != null) headers.set("X-Requester-Authorization", "Bearer " + token(requester));
        return http.exchange(path, method, new HttpEntity<>(headers), JsonNode.class);
    }

    @Test
    void workloadGrantAndRequesterCredentialsCannotSubstituteForEachOther() throws Exception {
        UUID device = laptop(PERSONAL);
        String path = reservation(device, PERSONAL);
        try {
            assertError(repair(HttpMethod.PUT, path, null), 401, "UNAUTHORIZED");
            assertError(workload(HttpMethod.PUT, path, PERSONAL, "repair", "invitation:verify"), 403, "FORBIDDEN");
            assertError(workload(HttpMethod.DELETE, path, null, "other", "device:reserve:repair"), 403, "FORBIDDEN");
            assertError(repair(HttpMethod.GET, path, null), 404, "NOT_FOUND");
            assertError(repair(HttpMethod.GET, path.replace(PERSONAL.toString(), "bad"), null),
                    422, "VALIDATION_FAILED");
        } finally {
            cleanReservations(device);
        }
    }

    private JsonNode state(ResponseEntity<JsonNode> response, int status, String expected) {
        assertThat(response.getStatusCode().value()).isEqualTo(status);
        var data = response.getBody().path("data");
        assertThat(data.path("state").asText()).isEqualTo(expected);
        return data;
    }

    @Test
    void reservationRequiresRepairGrantAndVerifiedPersonalOwnerOfActiveDevice() throws Exception {
        UUID device = laptop(RECLASSIFIED);
        String path = reservation(device, RECLASSIFIED);
        try {
            assertThat(http.exchange(path, HttpMethod.PUT, HttpEntity.EMPTY, String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(request(HttpMethod.PUT, path, RECLASSIFIED, null).getStatusCode().value()).isIn(401, 403);
            assertThat(repair(HttpMethod.PUT, path.replace("REPAIR", "DONATION"), RECLASSIFIED)
                    .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(repair(HttpMethod.PUT, reservation(device, PERSONAL), PERSONAL)
                    .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(repair(HttpMethod.PUT, path, PERSONAL).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            organizational = true;
            assertThat(repair(HttpMethod.PUT, path, RECLASSIFIED).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            organizational = false;
            assertThat(archive(device, RECLASSIFIED).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertError(repair(HttpMethod.PUT, path, RECLASSIFIED), 409, "DEVICE_ARCHIVED");
        } finally {
            organizational = false;
            cleanReservations(device);
        }
    }

    @Test
    void reservationRetriesPreserveBindingAndOldReleaseCannotClearSuccessor() throws Exception {
        UUID device = laptop(PERSONAL);
        String path = reservation(device, PERSONAL);
        try {
            var active = state(repair(HttpMethod.PUT, path, PERSONAL), 201, "ACTIVE");
            assertThat(active.path("acquiredAt").asText()).isNotBlank();
            assertThat(state(repair(HttpMethod.PUT, path, PERSONAL), 200, "ACTIVE")).isEqualTo(active);
            assertThat(state(repair(HttpMethod.GET, path, null), 200, "ACTIVE")).isEqualTo(active);
            String changed = path.replaceFirst("operationId=[^&]+", "operationId=" + UUID.randomUUID());
            assertError(repair(HttpMethod.PUT, changed, PERSONAL), 409, "RESERVATION_MISMATCH");
            assertError(repair(HttpMethod.DELETE, changed, null), 409, "RESERVATION_MISMATCH");
            assertError(archive(device, PERSONAL), 409, "DEVICE_RESERVED");
            var released = state(repair(HttpMethod.DELETE, path, null), 200, "RELEASED");
            assertError(repair(HttpMethod.PUT, path, PERSONAL), 409, "RESERVATION_CLOSED");
            String next = reservation(device, PERSONAL);
            state(repair(HttpMethod.PUT, next, PERSONAL), 201, "ACTIVE");
            assertThat(state(repair(HttpMethod.DELETE, path, null), 200, "RELEASED")).isEqualTo(released);
            state(repair(HttpMethod.GET, next, null), 200, "ACTIVE");
            assertThat(jdbc.queryForList("SELECT state FROM device_reservations WHERE device_id = ?",
                    String.class, device)).containsExactlyInAnyOrder("ACTIVE", "RELEASED");
            assertThat(outboxCount(device)).isOne();
        } finally {
            cleanReservations(device);
        }
    }

    @Test
    void cancellationBeforeAcquisitionSurvivesDelayedPutAndAllowsArchive() throws Exception {
        UUID device = laptop(PERSONAL);
        String path = reservation(device, PERSONAL);
        try {
            var cancelled = state(repair(HttpMethod.DELETE, path, null), 200, "CANCELLED");
            assertError(repair(HttpMethod.PUT, path, PERSONAL), 409, "RESERVATION_CLOSED");
            assertThat(state(repair(HttpMethod.GET, path, null), 200, "CANCELLED")).isEqualTo(cancelled);
            assertThat(archive(device, PERSONAL).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(outboxCount(device)).isEqualTo(2);
        } finally {
            cleanReservations(device);
        }
    }

    private ResponseEntity<JsonNode> archive(UUID device, UUID owner) throws Exception {
        return request(HttpMethod.POST, DEVICES + "/" + device + "/archive", owner, null);
    }

    @Test
    void competingReservationsHaveOneWinner() throws Exception {
        raceReservation(false);
    }

    @Test
    void archiveAndReservationCannotBothCommit() throws Exception {
        raceReservation(true);
    }

    private void raceReservation(boolean againstArchive) throws Exception {
        UUID device = laptop(PERSONAL);
        var pool = Executors.newFixedThreadPool(2);
        var start = new CyclicBarrier(2);
        try {
            Callable<ResponseEntity<JsonNode>> acquire = () -> {
                start.await(5, TimeUnit.SECONDS);
                return repair(HttpMethod.PUT, reservation(device, PERSONAL), PERSONAL);
            };
            var first = pool.submit(acquire);
            Callable<ResponseEntity<JsonNode>> archiveTask = () -> {
                start.await(5, TimeUnit.SECONDS);
                return archive(device, PERSONAL);
            };
            var second = pool.submit(againstArchive ? archiveTask : acquire);
            var a = first.get(15, TimeUnit.SECONDS);
            var b = second.get(15, TimeUnit.SECONDS);
            boolean archived = againstArchive && b.getStatusCode().value() == 200;
            if (archived) {
                assertError(a, 409, "DEVICE_ARCHIVED");
            } else if (a.getStatusCode().value() == 201) {
                state(a, 201, "ACTIVE");
                assertError(b, 409, "DEVICE_RESERVED");
            } else {
                assertError(a, 409, "DEVICE_RESERVED");
                assertThat(againstArchive).isFalse();
                state(b, 201, "ACTIVE");
            }
            assertThat(jdbc.queryForObject("SELECT count(*) FROM device_reservations WHERE device_id = ? "
                    + "AND state = 'ACTIVE'", Integer.class, device)).isEqualTo(archived ? 0 : 1);
            assertThat(request(HttpMethod.GET, DEVICES + "/" + device, PERSONAL, null)
                    .getBody().at("/data/status").asText()).isEqualTo(archived ? "ARCHIVED" : "ACTIVE");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
            cleanReservations(device);
        }
    }

    // REBOOT-91. Keep the eligibility grant separate from both write grants.
    private static final String RESERVE = "device:reserve:donation";
    private static final String TRANSFER = "device:transfer:donation";

    @org.springframework.boot.test.mock.mockito.SpyBean
    private com.reboot.device.repository.DeviceHistoryRepository transferHistory;

    private ResponseEntity<JsonNode> donation(HttpMethod method, String path, UUID actor) throws Exception {
        String scope = path.contains("/transfers/") ? TRANSFER : RESERVE;
        if (path.endsWith("/donation-eligibility")) scope = "device:eligibility:donation";
        return workload(method, path, actor, "reboot-device", "donation-service", "reboot-donation-service", scope);
    }

    private JsonNode snapshot(UUID device) throws Exception {
        var response = donation(HttpMethod.GET, "/api/v1/internal/devices/" + device + "/donation-eligibility", null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var data = response.getBody().required("data");
        assertThat(data.required("deviceId").asText()).isEqualTo(device.toString());
        assertThat(data.required("ownershipRevision").isIntegralNumber()).isTrue();
        assertThat(data.required("status").asText()).isEqualTo("ACTIVE");
        assertThat(data.has("serialNumber")).isFalse();
        return data;
    }

    private record Attempt(UUID device, UUID reservation, UUID operation, UUID recipient, long revision) {
        String path() {
            return "/api/v1/internal/devices/" + device + "/reservations/" + reservation
                    + "?purpose=DONATION&operationId=" + operation + "&requesterId=" + PERSONAL
                    + "&recipientOrganizationId=" + recipient + "&ownershipRevision=" + revision;
        }

        String transfer(UUID id) {
            return path().replace("?", "/transfers/" + id + "?");
        }
    }

    private Attempt attempt(UUID device) throws Exception {
        var data = snapshot(device);
        assertThat(data.required("ownerUserId").asText()).isEqualTo(PERSONAL.toString());
        assertThat(data.path("ownerOrganizationId").asText(null)).isNull();
        assertThat(data.required("reserved").booleanValue()).isFalse();
        return new Attempt(device, UUID.randomUUID(), UUID.randomUUID(), ORG, data.get("ownershipRevision").asLong());
    }

    @Test
    void donationRequiresDistinctWorkloadAndFreshIndividualOwner() throws Exception {
        UUID device = laptop(PERSONAL);
        try {
            String path = new Attempt(device, UUID.randomUUID(), UUID.randomUUID(), ORG, 1).path();
            assertThat(http.exchange(path, HttpMethod.PUT, HttpEntity.EMPTY, String.class).getStatusCode().value())
                    .isEqualTo(401);
            assertThat(request(HttpMethod.PUT, path, PERSONAL, null).getStatusCode().value()).isIn(401, 403);
            assertThat(repair(HttpMethod.PUT, path, PERSONAL).getStatusCode().value()).isEqualTo(403);
            assertThat(donation(HttpMethod.PUT, reservation(device, PERSONAL), PERSONAL).getStatusCode().value())
                    .isEqualTo(403);
            assertThat(workload(HttpMethod.PUT, path, PERSONAL, "other", "donation-service", "reboot-donation-service", RESERVE)
                    .getStatusCode().value()).isEqualTo(401);
            assertThat(workload(HttpMethod.PUT, path, PERSONAL, "reboot-device", "repair-service", "reboot-donation-service", RESERVE)
                    .getStatusCode().value()).isEqualTo(403);
            assertThat(workload(HttpMethod.PUT, path, PERSONAL, "reboot-device", "donation-service", "repair", RESERVE)
                    .getStatusCode().value()).isEqualTo(403);
            assertThat(workload(HttpMethod.PUT, path, PERSONAL, "reboot-device", "donation-service", "reboot-donation-service", TRANSFER)
                    .getStatusCode().value()).isEqualTo(403);
            path = attempt(device).path();
            assertThat(donation(HttpMethod.PUT, path, null).getStatusCode().value()).isEqualTo(401);
            assertThat(donation(HttpMethod.PUT, path, ADMIN).getStatusCode().value()).isEqualTo(403);
            String wrongOwner = path.replace(PERSONAL.toString(), RECLASSIFIED.toString());
            assertThat(donation(HttpMethod.PUT, wrongOwner, RECLASSIFIED).getStatusCode().value()).isEqualTo(403);
            state(donation(HttpMethod.PUT, path, PERSONAL), 201, "ACTIVE");
        } finally {
            cleanReservations(device);
        }
    }

    @Test
    void donationReplayBindsRecipientAndRevisionAndFencesObsoleteWrites() throws Exception {
        UUID device = laptop(PERSONAL);
        try {
            Attempt a = attempt(device);
            String path = a.path();
            String stale = path.replace("ownershipRevision=" + a.revision(), "ownershipRevision=" + (a.revision() + 1));
            assertThat(donation(HttpMethod.PUT, stale, PERSONAL).getStatusCode().value()).isEqualTo(409);
            var active = state(donation(HttpMethod.PUT, path, PERSONAL), 201, "ACTIVE");
            assertThat(active.required("recipientOrganizationId").asText()).isEqualTo(ORG.toString());
            assertThat(active.required("ownershipRevision").asLong()).isEqualTo(a.revision());
            assertThat(state(donation(HttpMethod.PUT, path, PERSONAL), 200, "ACTIVE")).isEqualTo(active);
            assertThat(state(donation(HttpMethod.GET, path, null), 200, "ACTIVE")).isEqualTo(active);
            String changed = path.replace(ORG.toString(), OTHER_ORG.toString());
            for (var method : java.util.List.of(HttpMethod.PUT, HttpMethod.GET, HttpMethod.DELETE)) {
                assertThat(donation(method, changed, method == HttpMethod.PUT ? PERSONAL : null)
                        .getStatusCode().value()).isEqualTo(409);
            }
            assertError(archive(device, PERSONAL), 409, "DEVICE_RESERVED");
            var released = state(donation(HttpMethod.DELETE, path, null), 200, "RELEASED");
            String late = attempt(device).path();
            state(donation(HttpMethod.DELETE, late, null), 200, "CANCELLED");
            assertThat(donation(HttpMethod.PUT, late, PERSONAL).getStatusCode().value()).isEqualTo(409);
            String next = reservation(device, PERSONAL);
            state(repair(HttpMethod.PUT, next, PERSONAL), 201, "ACTIVE");
            assertThat(state(donation(HttpMethod.DELETE, path, null), 200, "RELEASED")).isEqualTo(released);
            state(repair(HttpMethod.GET, next, null), 200, "ACTIVE");
            state(repair(HttpMethod.DELETE, next, null), 200, "RELEASED");
            assertThat(donation(HttpMethod.PUT, path, PERSONAL).getStatusCode().value()).isEqualTo(409);
        } finally {
            cleanReservations(device);
        }
    }

    @Test
    void repairAndDonationContendForOneActiveReservation() throws Exception {
        UUID device = laptop(PERSONAL);
        var start = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            String path = attempt(device).path();
            var first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return donation(HttpMethod.PUT, path, PERSONAL).getStatusCode().value();
            });
            var second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return repair(HttpMethod.PUT, reservation(device, PERSONAL), PERSONAL).getStatusCode().value();
            });
            assertThat(java.util.List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, 409);
            assertThat(jdbc.queryForList("select purpose from device_reservations where device_id=? and state='ACTIVE'",
                    String.class, device)).containsExactly(first.get() == 201 ? "DONATION" : "REPAIR");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
            cleanReservations(device);
        }
    }

    @Test
    void transferRequiresConsentExactBindingAndActiveInstitutionWriter() throws Exception {
        UUID device = laptop(PERSONAL);
        try {
            Attempt a = attempt(device);
            String transfer = a.transfer(UUID.randomUUID());
            assertThat(donation(HttpMethod.PUT, transfer, ADMIN).getStatusCode().value()).isIn(404, 409);
            state(donation(HttpMethod.PUT, a.path(), PERSONAL), 201, "ACTIVE");
            assertThat(donation(HttpMethod.PUT, transfer, null).getStatusCode().value()).isEqualTo(401);
            assertThat(workload(HttpMethod.PUT, transfer, ADMIN, "reboot-device", "donation-service", "reboot-donation-service", RESERVE)
                    .getStatusCode().value()).isEqualTo(403);
            for (UUID actor : java.util.List.of(PERSONAL, MEMBER, REVOKED, OTHER_OWNER)) {
                assertThat(donation(HttpMethod.PUT, transfer, actor).getStatusCode().value()).isEqualTo(403);
            }
            for (String changed : java.util.List.of(transfer.replace(a.operation().toString(), UUID.randomUUID().toString()),
                    transfer.replace(ORG.toString(), OTHER_ORG.toString()),
                    transfer.replace("ownershipRevision=" + a.revision(), "ownershipRevision=" + (a.revision() + 1)))) {
                assertThat(donation(HttpMethod.PUT, changed, ADMIN).getStatusCode().value()).isEqualTo(409);
            }
            assertThat(donation(HttpMethod.GET, transfer, null).getStatusCode().value()).isEqualTo(404);
            state(donation(HttpMethod.GET, a.path(), null), 200, "ACTIVE");
            state(donation(HttpMethod.DELETE, a.path(), null), 200, "RELEASED");
            Attempt inactive = new Attempt(device, UUID.randomUUID(), UUID.randomUUID(), OTHER_ORG, a.revision());
            state(donation(HttpMethod.PUT, inactive.path(), PERSONAL), 201, "ACTIVE");
            assertThat(donation(HttpMethod.PUT, inactive.transfer(UUID.randomUUID()), OTHER_OWNER)
                    .getStatusCode().value()).isEqualTo(403);
        } finally {
            cleanReservations(device);
        }
    }

    private long deviceVersion(UUID device) {
        return jdbc.queryForObject("select version from devices where id=?", Long.class, device);
    }

    private int historyCount(UUID device) {
        return jdbc.queryForObject("select count(*) from device_history where device_id=?", Integer.class, device);
    }

    @Test
    void committedTransferReplaysStoredProofAndChangesOwnershipExactlyOnce() throws Exception {
        UUID device = laptop(PERSONAL);
        try {
            Attempt a = attempt(device);
            UUID id = UUID.randomUUID();
            String transfer = a.transfer(id);
            state(donation(HttpMethod.PUT, a.path(), PERSONAL), 201, "ACTIVE");
            long version = deviceVersion(device);
            int history = historyCount(device);
            var created = donation(HttpMethod.PUT, transfer, ADMIN);
            assertThat(created.getStatusCode().value()).isEqualTo(201);
            var proof = created.getBody().required("data");
            assertThat(proof.required("outcome").asText()).isEqualTo("COMMITTED");
            assertThat(proof.required("transferId").asText()).isEqualTo(id.toString());
            assertThat(proof.required("reservationId").asText()).isEqualTo(a.reservation().toString());
            assertThat(proof.required("deviceId").asText()).isEqualTo(device.toString());
            assertThat(proof.required("donorId").asText()).isEqualTo(PERSONAL.toString());
            assertThat(proof.required("recipientOrganizationId").asText()).isEqualTo(ORG.toString());
            assertThat(proof.required("oldRevision").asLong()).isEqualTo(a.revision());
            assertThat(proof.required("newRevision").asLong()).isEqualTo(a.revision() + 1);
            assertThat(proof.required("committedAt").asText(null)).isNotBlank();
            for (var method : java.util.List.of(HttpMethod.GET, HttpMethod.PUT)) {
                var replay = donation(method, transfer, method == HttpMethod.PUT ? ADMIN : null);
                assertThat(replay.getStatusCode().value()).isEqualTo(200);
                assertThat(replay.getBody().required("data")).isEqualTo(proof);
            }
            assertThat(donation(HttpMethod.GET, transfer.replace(ORG.toString(), OTHER_ORG.toString()), null)
                    .getStatusCode().value()).isEqualTo(409);
            assertThat(donation(HttpMethod.PUT, a.transfer(UUID.randomUUID()), ADMIN).getStatusCode().value()).isEqualTo(409);
            assertThat(donation(HttpMethod.DELETE, a.path(), null).getStatusCode().value()).isEqualTo(409);
            var completed = state(donation(HttpMethod.GET, a.path(), null), 200, "COMPLETED");
            assertThat(completed.required("closedAt").asText(null)).isNotBlank();
            assertThat(jdbc.queryForObject("select owner_user_id is null and owner_organization_id=? from devices where id=?",
                    Boolean.class, ORG, device)).isTrue();
            assertThat(snapshot(device).get("ownershipRevision").asLong()).isEqualTo(a.revision() + 1);
            assertThat(deviceVersion(device)).isEqualTo(version + 1);
            assertThat(historyCount(device)).isEqualTo(history + 1);
        } finally {
            cleanReservations(device);
        }
    }

    @Test
    void historyWriteFailureRollsBackTransferAndCompletion() throws Exception {
        UUID device = laptop(PERSONAL);
        try {
            Attempt a = attempt(device);
            String transfer = a.transfer(UUID.randomUUID());
            state(donation(HttpMethod.PUT, a.path(), PERSONAL), 201, "ACTIVE");
            long version = deviceVersion(device);
            int history = historyCount(device);
            org.mockito.Mockito.doThrow(new IllegalStateException("simulated history failure"))
                    .when(transferHistory).saveAndFlush(org.mockito.ArgumentMatchers.any(
                            com.reboot.device.model.DeviceHistory.class));
            assertThat(donation(HttpMethod.PUT, transfer, INSTITUTION_OWNER).getStatusCode().value()).isEqualTo(500);
            org.mockito.Mockito.verify(transferHistory).saveAndFlush(org.mockito.ArgumentMatchers.argThat(
                    (com.reboot.device.model.DeviceHistory h) -> h.getId().getDeviceId().equals(device)
                            && h.getId().getDeviceVersion() == version + 1));
            assertThat(deviceVersion(device)).isEqualTo(version);
            assertThat(historyCount(device)).isEqualTo(history);
            var data = snapshot(device);
            assertThat(data.required("ownerUserId").asText()).isEqualTo(PERSONAL.toString());
            assertThat(data.get("ownershipRevision").asLong()).isEqualTo(a.revision());
            state(donation(HttpMethod.GET, a.path(), null), 200, "ACTIVE");
            assertThat(donation(HttpMethod.GET, transfer, null).getStatusCode().value()).isEqualTo(404);
            org.mockito.Mockito.reset(transferHistory);
            assertThat(donation(HttpMethod.PUT, transfer, INSTITUTION_OWNER).getStatusCode().value()).isEqualTo(201);
            assertThat(historyCount(device)).isEqualTo(history + 1);
        } finally {
            cleanReservations(device);
        }
    }

    @Test
    void publicationWorkloadCanOnlyReadMatchingDeviceEvidence() throws Exception {
        UUID device = laptop(PERSONAL);
        try {
            Attempt a = attempt(device);
            String path = "/api/v1/internal/devices/" + device + "/donation-eligibility?reservationId="
                    + a.reservation() + "&operationId=" + a.operation();
            state(donation(HttpMethod.PUT, a.path(), PERSONAL), 201, "ACTIVE");
            assertThat(publicationRead(path).getStatusCode().value()).isEqualTo(200);
            assertThat(publicationRead(path.replace(a.operation().toString(), UUID.randomUUID().toString()))
                    .getStatusCode().value()).isEqualTo(409);
            assertThat(workload(HttpMethod.DELETE, a.path(), null, "reboot-device", "publication-service",
                    "reboot-publication-service", RESERVE).getStatusCode().value()).isEqualTo(403);
            state(donation(HttpMethod.GET, a.path(), null), 200, "ACTIVE");
        } finally {
            cleanReservations(device);
        }
    }

    private ResponseEntity<JsonNode> publicationRead(String path) throws Exception {
        return workload(HttpMethod.GET, path, null, "reboot-device", "publication-service",
                "reboot-publication-service", "device:eligibility:donation");
    }

    @org.junit.jupiter.api.Nested
    @org.junit.jupiter.api.TestMethodOrder(org.junit.jupiter.api.MethodOrderer.OrderAnnotation.class)
    class RestartRecovery {
        private static Attempt committed;
        private static UUID transferId;
        private static JsonNode evidence;

        @Test
        @org.junit.jupiter.api.Order(1)
        @org.springframework.test.annotation.DirtiesContext
        void commitBeforeApplicationContextRestart() throws Exception {
            UUID device = laptop(PERSONAL);
            try {
                committed = attempt(device);
                transferId = UUID.randomUUID();
                state(donation(HttpMethod.PUT, committed.path(), PERSONAL), 201, "ACTIVE");
                var response = donation(HttpMethod.PUT, committed.transfer(transferId), ADMIN);
                assertThat(response.getStatusCode().value()).isEqualTo(201);
                evidence = response.getBody().required("data");
            } finally {
                if (evidence == null) cleanReservations(device);
            }
        }

        @Test
        @org.junit.jupiter.api.Order(2)
        void recoverAfterApplicationContextRestartWithoutAnotherReceipt() throws Exception {
            assertThat(evidence).isNotNull();
            try {
                int count = historyCount(committed.device());
                for (HttpMethod method : java.util.List.of(HttpMethod.GET, HttpMethod.PUT)) {
                    var response = donation(method, committed.transfer(transferId), null);
                    assertThat(response.getStatusCode().value()).isEqualTo(200);
                    assertThat(response.getBody().required("data")).isEqualTo(evidence);
                }
                assertThat(historyCount(committed.device())).isEqualTo(count);
            } finally {
                cleanReservations(committed.device());
            }
        }
    }

    private void cleanReservations(UUID device) {
        // Keep missing migrations from hiding the original HTTP failure during RED.
        if (Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT to_regclass('device_reservations') IS NOT NULL", Boolean.class))) {
            jdbc.update("delete from device_transfers where reservation_id in "
                    + "(select reservation_id from device_reservations where device_id=?)", device);
            jdbc.update("DELETE FROM device_reservations WHERE device_id = ?", device);
        }
        clean(device);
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
                            """.formatted(actor, java.util.Set.of(ADMIN, MEMBER, REVOKED, OTHER_OWNER, INSTITUTION_OWNER)
                                    .contains(actor)
                                    || (RECLASSIFIED.equals(actor) && organizational)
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
                        {"organizationId":"%1$s","userId":"%4$s","role":"ADMIN","status":"REVOKED"},
                        {"organizationId":"%1$s","userId":"%5$s","role":"OWNER","status":"ACTIVE"}
                    ]}
                    """.formatted(ORG, ADMIN, MEMBER, REVOKED, INSTITUTION_OWNER)));
            server.createContext("/api/v1/organizations/" + SLOW_ORG + "/members", DeviceControllerIT::delay);
            server.createContext("/api/v1/organizations/" + OTHER_ORG + "/members", exchange -> respond(exchange, """
                    {"data":[{"organizationId":"%s","userId":"%s","role":"OWNER","status":"ACTIVE"}]}
                    """.formatted(OTHER_ORG, OTHER_OWNER)));
            server.createContext("/api/v1/organizations/" + ORG, exchange -> respond(exchange, """
                    {"data":{"id":"%s","organizationType":"INSTITUTION","status":"ACTIVE"}}
                    """.formatted(ORG)));
            server.createContext("/api/v1/organizations/" + OTHER_ORG, exchange -> respond(exchange, """
                    {"data":{"id":"%s","organizationType":"INSTITUTION","status":"INACTIVE"}}
                    """.formatted(OTHER_ORG)));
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
