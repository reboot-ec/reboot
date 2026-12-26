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
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.client.RestTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"device.outbox.enabled=false", "device.jwt.secret=" + DeviceRecyclingReservationIT.SECRET,
                "reservation.issuer=https://issuer.test", "reservation.jwks-uri=https://issuer.test/keys",
                "reservation.audience=reboot-device", "reservation.subject=repair-service",
                "reservation.client-id=repair", "reservation.recycling.subject=reboot-recycling-service",
                "reservation.publication.subject=publication-service"})
class DeviceRecyclingReservationIT {

    static final String SECRET = "device-recycling-it-key-32-bytes";
    private static final HttpServer IDENTITY = identity();

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private RSAKey workloadKey;

    private final UUID owner = UUID.randomUUID();
    private UUID device;

    @TestConfiguration
    static class Keys {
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
        String url = "http://127.0.0.1:" + IDENTITY.getAddress().getPort();
        registry.add("device.identity-url", () -> url);
        registry.add("device.organization-url", () -> url);
    }

    @AfterAll
    static void stopIdentity() {
        IDENTITY.stop(0);
    }

    @BeforeEach
    void createDevice() throws Exception {
        http.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        var headers = new HttpHeaders();
        headers.setBearerAuth(userToken(owner));
        headers.setContentType(MediaType.APPLICATION_JSON);
        var created = http.exchange("/api/v1/devices", HttpMethod.POST,
                new HttpEntity<>("{\"deviceType\":\"Laptop\"}", headers), JsonNode.class);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        device = UUID.fromString(created.getBody().at("/data/id").asText());
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM device_reservations WHERE device_id=?", device);
        // Absent before V6: keep the original HTTP failure visible during RED.
        if (Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT to_regclass('device_recycling_consents') IS NOT NULL", Boolean.class))) {
            jdbc.update("DELETE FROM device_recycling_consents WHERE device_id=?", device);
        }
        jdbc.update("DELETE FROM device_outbox WHERE device_id=?", device);
        jdbc.update("DELETE FROM device_history WHERE device_id=?", device);
        jdbc.update("DELETE FROM devices WHERE id=?", device);
    }

    @Test
    void eligibilityIsReadableByRecyclingAndPublicationOnly() throws Exception {
        String path = base() + "/eligibility/recycling";
        var response = recycling(HttpMethod.GET, path, "device:eligibility:recycling", null);
        status(response, 200);
        assertThat(response.getBody().at("/data/ownerUserId").asText()).isEqualTo(owner.toString());
        assertThat(response.getBody().at("/data/reserved").asBoolean()).isFalse();
        status(publication(HttpMethod.GET, path, "device:eligibility:recycling"), 200);
        status(call(HttpMethod.GET, path, "repair-service", "repair", "device:reserve:repair", null), 403);
    }

    @Test
    void consentIsIdempotentAndBoundToTheOwnerAndRequest() throws Exception {
        var request = new Request(1);
        status(consent(HttpMethod.PUT, request, null), 401);
        status(consent(HttpMethod.PUT, request, UUID.randomUUID()), 403);
        status(consent(HttpMethod.PUT, new Request(2), owner), 409);
        status(consent(HttpMethod.PUT, request, owner), 201);
        status(consent(HttpMethod.PUT, request, owner), 200);
        status(consent(HttpMethod.GET, request, null), 200);
        var other = request.consentPath().replace(request.provider.toString(), UUID.randomUUID().toString());
        status(recycling(HttpMethod.GET, other, "device:consent:recycling", null), 409);
    }

    @Test
    void revocationBeforeRegistrationLeavesATombstone() throws Exception {
        var request = new Request(1);
        status(consent(HttpMethod.DELETE, request, null), 200);
        status(consent(HttpMethod.PUT, request, owner), 409);
        status(reserve(HttpMethod.PUT, request), 409);
    }

    @Test
    void reservationNeedsConsentAndSupportsReplayReadAndRelease() throws Exception {
        var request = new Request(1);
        status(reserve(HttpMethod.PUT, request), 409);
        status(consent(HttpMethod.PUT, request, owner), 201);
        status(reserve(HttpMethod.PUT, request), 201);
        status(reserve(HttpMethod.PUT, request), 200);
        status(publication(HttpMethod.GET, request.reservationPath(), "device:reserve:recycling"), 200);
        status(publication(HttpMethod.PUT, request.reservationPath(), "device:reserve:recycling"), 403);
        status(reserve(HttpMethod.DELETE, request), 200);
        status(reserve(HttpMethod.PUT, request), 409);
        assertThat(active()).isZero();
    }

    @Test
    void recyclingNeverOverridesARepairReservation() throws Exception {
        var request = new Request(1);
        String repair = base() + "/reservations/" + UUID.randomUUID() + "?purpose=REPAIR&operationId="
                + UUID.randomUUID() + "&requesterId=" + owner;
        status(call(HttpMethod.PUT, repair, "repair-service", "repair", "device:reserve:repair", owner), 201);
        status(consent(HttpMethod.PUT, request, owner), 201);
        status(reserve(HttpMethod.PUT, request), 409);
        assertThat(active()).isEqualTo(1);
    }

    @Test
    void concurrentRecyclingReservationsHaveOneWinner() throws Exception {
        var first = new Request(1);
        var second = new Request(1);
        status(consent(HttpMethod.PUT, first, owner), 201);
        status(consent(HttpMethod.PUT, second, owner), 201);
        var one = CompletableFuture.supplyAsync(() -> acquire(first));
        var two = CompletableFuture.supplyAsync(() -> acquire(second));
        assertThat(java.util.List.of(one.join(), two.join())).containsExactlyInAnyOrder(201, 409);
        assertThat(active()).isEqualTo(1);
    }

    @Test
    void invalidWorkloadsAndBindingsAreRejected() throws Exception {
        var request = new Request(1);
        status(http.getForEntity(request.reservationPath(), JsonNode.class), 401);
        status(recycling(HttpMethod.GET, request.reservationPath(), "device:reserve:repair", null), 403);
        status(call(HttpMethod.GET, request.reservationPath(), "donation-service", "reboot-donation-service",
                "device:reserve:recycling", null), 403);
        String incomplete = base() + "/reservations/" + UUID.randomUUID() + "?purpose=RECYCLING";
        status(recycling(HttpMethod.PUT, incomplete, "device:reserve:recycling", null), 400);
    }

    private final class Request {
        final UUID consentId = UUID.randomUUID();
        final UUID reservationId = UUID.randomUUID();
        final UUID provider = UUID.randomUUID();
        final UUID operation = UUID.randomUUID();
        final long revision;

        Request(long revision) {
            this.revision = revision;
        }

        private String binding() {
            return "operationId=" + operation + "&requesterId=" + owner + "&providerOrganizationId=" + provider
                    + "&ownershipRevision=" + revision;
        }

        String consentPath() {
            return base() + "/recycling-consents/" + consentId + "?" + binding() + "&reservationId=" + reservationId;
        }

        String reservationPath() {
            return base() + "/reservations/" + reservationId + "?purpose=RECYCLING&" + binding()
                    + "&consentId=" + consentId;
        }
    }

    private String base() {
        return "/api/v1/internal/devices/" + device;
    }

    private int active() {
        return jdbc.queryForObject("SELECT count(*) FROM device_reservations WHERE device_id=? AND state='ACTIVE'",
                Integer.class, device);
    }

    private static void status(ResponseEntity<JsonNode> response, int expected) {
        assertThat(response.getStatusCode().value()).isEqualTo(expected);
    }

    private ResponseEntity<JsonNode> consent(HttpMethod method, Request request, UUID requester) throws Exception {
        return recycling(method, request.consentPath(), "device:consent:recycling", requester);
    }

    private ResponseEntity<JsonNode> reserve(HttpMethod method, Request request) throws Exception {
        return recycling(method, request.reservationPath(), "device:reserve:recycling", null);
    }

    private int acquire(Request request) {
        try {
            return reserve(HttpMethod.PUT, request).getStatusCode().value();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private ResponseEntity<JsonNode> recycling(HttpMethod method, String path, String scope, UUID requester)
            throws Exception {
        return call(method, path, "reboot-recycling-service", "reboot-recycling-service", scope, requester);
    }

    private ResponseEntity<JsonNode> publication(HttpMethod method, String path, String scope) throws Exception {
        return call(method, path, "publication-service", "reboot-publication-service", scope, null);
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String subject, String client,
                                          String scope, UUID requester) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer("https://issuer.test").audience("reboot-device")
                .subject(subject).claim("azp", client).claim("scope", scope)
                .issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(120))).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("fixture").build(), claims);
        jwt.sign(new RSASSASigner(workloadKey));
        var headers = new HttpHeaders();
        headers.setBearerAuth(jwt.serialize());
        if (requester != null) headers.set("X-Requester-Authorization", "Bearer " + userToken(requester));
        return http.exchange(path, method, new HttpEntity<>(headers), JsonNode.class);
    }

    private static String userToken(UUID actor) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject(actor.toString())
                .expirationTime(Date.from(Instant.now().plusSeconds(60))).build();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(SECRET));
        return jwt.serialize();
    }

    private static HttpServer identity() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/identity/me", exchange -> {
                try {
                    String bearer = exchange.getRequestHeaders().getFirst("Authorization");
                    String actor = SignedJWT.parse(bearer.substring(7)).getJWTClaimsSet().getSubject();
                    byte[] body = """
                            {"data":{"id":"%s","email":"owner@example.test","status":"ACTIVE","roles":["USER"],
                             "classificationStatus":"VERIFIED","accountCategory":"INDIVIDUAL"}}
                            """.formatted(actor).getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } catch (java.text.ParseException exception) {
                    exchange.sendResponseHeaders(401, -1);
                } finally {
                    exchange.close();
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot start test identity.", exception);
        }
    }
}
