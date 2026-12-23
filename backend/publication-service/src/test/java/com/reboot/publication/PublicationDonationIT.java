package com.reboot.publication;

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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

// REBOOT-91. Isolate the private workload verifier and loopback dependencies from persistence-only tests.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "publication.messaging.enabled=false", "publication.jwt.secret=" + PublicationDonationIT.SECRET,
        "donation.issuer=https://issuer.test", "donation.jwks-uri=https://issuer.test/keys",
        "donation.audience=reboot-publication", "donation.subject=donation-service", "donation.enabled=true"})
class PublicationDonationIT {
    static final String SECRET = "publication-donation-it-key-32-bytes";
    private static final String PUBLIC = "/api/v1/publications";
    private static final String INTERNAL = "/api/v1/internal/publications/";
    private static final UUID DONOR = UUID.randomUUID();
    private static final java.util.concurrent.ExecutorService HANDLERS = Executors.newCachedThreadPool();
    private static final HttpServer UPSTREAM = upstream();
    private static java.nio.file.Path tokenFile;
    private static volatile String readerToken;
    private static volatile long revision;
    private static volatile boolean unavailable;
    private static volatile Gate delayedRead;

    private record Gate(CountDownLatch captured, CountDownLatch resume) {}

    @Autowired private TestRestTemplate http;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private RSAKey key;

    private final UUID device = UUID.randomUUID();
    private final UUID reservation = UUID.randomUUID();
    private final UUID attempt = UUID.randomUUID();
    private String user;
    private String id;
    private long version;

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
    static void configure(DynamicPropertyRegistry registry) throws IOException {
        tokenFile = java.nio.file.Files.createTempFile("publication-it-", ".jwt");
        registry.add("donation.device-token-file", () -> tokenFile.toString());
        PublicationPersistenceIT.localPostgres(registry);
        String base = "http://127.0.0.1:" + UPSTREAM.getAddress().getPort();
        registry.add("publication.identity-url", () -> base);
        registry.add("publication.device-url", () -> base);
    }

    private static HttpServer upstream() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/identity/me", exchange -> respond(exchange, """
                    {"data":{"id":"%s","email":"donor@example.test","status":"ACTIVE","roles":["USER"],
                    "classificationStatus":"VERIFIED","accountCategory":"INDIVIDUAL"}}
                    """.formatted(DONOR)));
            server.createContext("/api/v1/devices/", PublicationDonationIT::deviceEvidence);
            server.createContext("/api/v1/internal/devices/", PublicationDonationIT::deviceEvidence);
            server.setExecutor(HANDLERS);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void deviceEvidence(HttpExchange exchange) throws IOException {
        if (unavailable) {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
            return;
        }
        String path = exchange.getRequestURI().getPath();
        String device = path.substring(path.indexOf("/devices/") + "/devices/".length()).split("/")[0];
        if (path.contains("/internal/") && !("Bearer " + readerToken)
                .equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
            return;
        }
        boolean reserved = path.endsWith("/donation-eligibility") && exchange.getRequestURI().getQuery() != null;
        long captured = revision;
        Gate gate = delayedRead;
        if (gate != null && path.endsWith("/publication-access")) {
            delayedRead = null;
            gate.captured().countDown();
            try {
                if (!gate.resume().await(5, TimeUnit.SECONDS)) throw new IOException("Closure timed out");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }
        respond(exchange, """
                {"data":{"id":"%1$s","deviceId":"%1$s","status":"ACTIVE","condition":"WORKING","version":12,
                "ownerUserId":"%2$s","ownerOrganizationId":null,"ownershipRevision":%3$d,"reserved":%4$b}}
                """.formatted(device, DONOR, captured, reserved));
    }

    private static void respond(HttpExchange exchange, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var body = exchange.getResponseBody()) {
            body.write(bytes);
        }
    }

    @AfterAll
    static void stop() throws IOException {
        UPSTREAM.stop(0);
        HANDLERS.shutdownNow();
        java.nio.file.Files.deleteIfExists(tokenFile);
    }

    @BeforeEach
    void setup() throws Exception {
        http.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        readerToken = grant("reboot-device", "publication-service", "reboot-publication-service",
                "device:eligibility:donation");
        java.nio.file.Files.writeString(tokenFile, readerToken);
        revision = 7;
        unavailable = false;
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), new JWTClaimsSet.Builder()
                .subject(DONOR.toString()).expirationTime(Date.from(Instant.now().plusSeconds(120))).build());
        jwt.sign(new MACSigner(SECRET));
        user = jwt.serialize();
    }

    @AfterEach
    void clean() {
        delayedRead = null;
        unavailable = false;
        jdbc.update("delete from publication_outbox where publication_id in (select id from publications where device_id=?)",
                device);
        jdbc.update("delete from donation_holds where device_id=?", device);
        jdbc.update("delete from publications where device_id=?", device);
        jdbc.update("delete from device_observations where device_id=?", device);
    }

    private String grant(String audience, String subject, String client, String scope) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer("https://issuer.test").audience(audience)
                .subject(subject).claim("azp", client).claim("scope", scope).issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plusSeconds(120))).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("fixture").build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String bearer, String body) {
        var headers = new HttpHeaders();
        if (bearer != null) headers.setBearerAuth(bearer);
        if (body != null) headers.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> internal(HttpMethod method, String path) throws Exception {
        String action = path.endsWith("/donation-eligibility") ? "eligibility"
                : path.contains("/closure?") ? "close" : "hold";
        return call(method, path, grant("reboot-publication", "donation-service", "reboot-donation-service",
                "publication:" + action + ":donation"), null);
    }

    private JsonNode data(ResponseEntity<JsonNode> response, Integer... statuses) {
        assertThat(response.getStatusCode().value()).isIn(statuses);
        return response.getBody().required("data");
    }

    private ResponseEntity<JsonNode> create() {
        return call(POST, PUBLIC, user, """
                {"deviceId":"%1$s","publicationType":"DONATION","category":"%1$s","title":"Laptop"}
                """.formatted(device));
    }

    private void publish() {
        id = data(create(), 201).required("id").asText();
        var listing = data(call(POST, PUBLIC + "/" + id + "/publish", user, null), 200);
        assertThat(listing.required("status").asText()).isEqualTo("PUBLISHED");
        version = listing.required("version").asLong();
    }

    private String hold() {
        return INTERNAL + id + "/donation-holds/" + attempt + "?deviceId=" + device + "&donorId=" + DONOR
                + "&ownershipRevision=7&listingVersion=" + version + "&reservationId=" + reservation;
    }

    private String closure() {
        return hold().replace("?", "/closure?");
    }

    private JsonNode evidence(ResponseEntity<JsonNode> response, String state, Integer... statuses) {
        var proof = data(response, statuses);
        assertThat(proof.required("state").asText()).isEqualTo(state);
        assertThat(proof.required("publicationId").asText()).isEqualTo(id);
        assertThat(proof.required("deviceId").asText()).isEqualTo(device.toString());
        assertThat(proof.required("attemptId").asText()).isEqualTo(attempt.toString());
        assertThat(proof.required("donorId").asText()).isEqualTo(DONOR.toString());
        assertThat(proof.required("reservationId").asText()).isEqualTo(reservation.toString());
        assertThat(proof.required("ownershipRevision").asLong()).isEqualTo(7);
        assertThat(proof.required("listingVersion").asLong()).isEqualTo(version);
        return proof;
    }

    private void visible(boolean expected) {
        assertThat(call(GET, PUBLIC + "/" + id, null, null).getStatusCode().value()).isEqualTo(expected ? 200 : 404);
        var page = data(call(GET, PUBLIC + "?category=" + device, null, null), 200);
        assertThat(page.required("totalElements").asInt()).isEqualTo(expected ? 1 : 0);
        assertThat(page.required("items").size()).isEqualTo(expected ? 1 : 0);
        if (expected) assertThat(page.at("/items/0/id").asText()).isEqualTo(id);
    }

    private long currentVersion() {
        return jdbc.queryForObject("select version from publications where id=?", Long.class, UUID.fromString(id));
    }

    @Test
    void privateEligibilityRequiresDonationWorkloadAndReturnsOwnerAndBothVersions() throws Exception {
        publish();
        String path = INTERNAL + id + "/donation-eligibility";
        assertThat(call(GET, path, null, null).getStatusCode().value()).isEqualTo(401);
        assertThat(call(GET, path, user, null).getStatusCode().value()).isIn(401, 403);
        String scope = "publication:eligibility:donation";
        assertThat(call(GET, path, grant("reboot-device", "donation-service", "reboot-donation-service", scope), null)
                .getStatusCode().value()).isEqualTo(401);
        for (String invalid : List.of(grant("reboot-publication", "repair-service", "reboot-donation-service", scope),
                grant("reboot-publication", "donation-service", "repair", scope),
                grant("reboot-publication", "donation-service", "reboot-donation-service", "publication:hold:donation"))) {
            assertThat(call(GET, path, invalid, null).getStatusCode().value()).isEqualTo(403);
        }
        var snapshot = data(internal(GET, path), 200);
        assertThat(snapshot.required("ownerUserId").asText()).isEqualTo(DONOR.toString());
        assertThat(snapshot.required("deviceId").asText()).isEqualTo(device.toString());
        assertThat(snapshot.required("publicationType").asText()).isEqualTo("DONATION");
        assertThat(snapshot.required("status").asText()).isEqualTo("PUBLISHED");
        assertThat(snapshot.required("version").asLong()).isEqualTo(version);
        assertThat(snapshot.required("ownershipRevision").asLong()).isEqualTo(7);
        assertThat(snapshot.required("available").booleanValue()).isTrue();
        assertThat(snapshot.has("serialNumber")).isFalse();
    }

    @Test
    void exactHoldReplayHidesBothPublicReadsAndBlocksOwnerAndCompetingAttempts() throws Exception {
        publish();
        visible(true);
        assertThat(internal(PUT, hold().replace("listingVersion=" + version, "listingVersion=" + (version + 1)))
                .getStatusCode().value()).isEqualTo(409);
        var held = evidence(internal(PUT, hold()), "HELD", 200, 201);
        assertThat(evidence(internal(PUT, hold()), "HELD", 200)).isEqualTo(held);
        assertThat(evidence(internal(GET, hold()), "HELD", 200)).isEqualTo(held);
        String changed = hold().replace(reservation.toString(), UUID.randomUUID().toString());
        for (HttpMethod method : List.of(PUT, GET, DELETE)) {
            assertThat(internal(method, changed).getStatusCode().value()).isEqualTo(409);
        }
        assertThat(internal(PUT, hold().replace(attempt.toString(), UUID.randomUUID().toString()))
                .getStatusCode().value()).isEqualTo(409);
        for (String action : List.of("close", "cancel")) {
            assertThat(call(POST, PUBLIC + "/" + id + "/" + action, user, null).getStatusCode().value()).isEqualTo(409);
        }
        assertThat(currentVersion()).isEqualTo(version + 1);
        visible(false);
    }

    @Test
    void releaseKeepsListingHiddenOnUncertaintyThenRestoresOnceAfterRevalidation() throws Exception {
        publish();
        evidence(internal(PUT, hold()), "HELD", 200, 201);
        unavailable = true;
        assertThat(internal(DELETE, hold()).getStatusCode().value()).isEqualTo(503);
        visible(false);
        unavailable = false;
        var released = evidence(internal(DELETE, hold()), "RELEASED", 200);
        assertThat(evidence(internal(DELETE, hold()), "RELEASED", 200)).isEqualTo(released);
        assertThat(currentVersion()).isEqualTo(version + 2);
        visible(true);
        assertThat(data(call(POST, PUBLIC + "/" + id + "/close", user, null), 200)
                .required("status").asText()).isEqualTo("CLOSED");
    }

    @Test
    void releaseBeforeAcquireTombstonesTheAttemptWithoutHidingTheListing() throws Exception {
        publish();
        assertThat(internal(GET, hold()).getStatusCode().value()).isEqualTo(404);
        var released = evidence(internal(DELETE, hold()), "RELEASED", 200);
        assertThat(internal(PUT, hold()).getStatusCode().value()).isEqualTo(409);
        assertThat(evidence(internal(GET, hold()), "RELEASED", 200)).isEqualTo(released);
        visible(true);
    }

    @Test
    void closureProofSurvivesRemovalFromActiveIndexAndReplayDoesNotRepeatOutbox() throws Exception {
        publish();
        evidence(internal(PUT, hold()), "HELD", 200, 201);
        var proof = evidence(internal(PUT, closure()), "CLOSED", 200, 201);
        assertThat(evidence(internal(GET, closure()), "CLOSED", 200)).isEqualTo(proof);
        assertThat(evidence(internal(PUT, closure()), "CLOSED", 200)).isEqualTo(proof);
        assertThat(internal(DELETE, hold()).getStatusCode().value()).isEqualTo(409);
        assertThat(internal(PUT, hold()).getStatusCode().value()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select status from publications where id=?", String.class, UUID.fromString(id)))
                .isEqualTo("CLOSED");
        assertThat(jdbc.queryForObject("""
                select count(*) from publication_outbox where publication_id=?
                and payload->>'eventType'='publication.closed.v1'
                """, Integer.class, UUID.fromString(id))).isOne();
        visible(false);
        assertThat(create().getStatusCode().value()).isEqualTo(409);
    }

    @Test
    void closureFencesConcurrentCreationUsingAnEarlierDeviceSnapshot() throws Exception {
        publish();
        evidence(internal(PUT, hold()), "HELD", 200, 201);
        var gate = new Gate(new CountDownLatch(1), new CountDownLatch(1));
        var pool = Executors.newSingleThreadExecutor();
        try {
            delayedRead = gate;
            var writer = pool.submit(this::create);
            assertThat(gate.captured().await(5, TimeUnit.SECONDS)).isTrue();
            evidence(internal(PUT, closure()), "CLOSED", 200, 201);
            gate.resume().countDown();
            assertThat(writer.get(10, TimeUnit.SECONDS).getStatusCode().value()).isEqualTo(409);
            assertThat(jdbc.queryForObject("select count(*) from publications where device_id=?", Integer.class, device))
                    .isOne();
        } finally {
            gate.resume().countDown();
            pool.shutdown();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void heldListingSurvivesScopeConfusionAndDelayedReleaseOfPreviousAttempt() throws Exception {
        publish();
        var first = hold();
        evidence(internal(PUT, first), "HELD", 200, 201);
        var wrong = grant("reboot-publication", "donation-service", "reboot-donation-service",
                "publication:hold:donation");
        assertThat(call(PUT, closure(), wrong, null).getStatusCode().value()).isEqualTo(403);
        revision++;
        assertThat(internal(DELETE, first).getStatusCode().value()).isEqualTo(409);
        visible(false);
        revision--;
        evidence(internal(DELETE, first), "RELEASED", 200);
        String next = first.replace(attempt.toString(), UUID.randomUUID().toString())
                .replace(reservation.toString(), UUID.randomUUID().toString())
                .replace("listingVersion=" + version, "listingVersion=" + currentVersion());
        assertThat(data(internal(PUT, next), 200, 201).required("state").asText()).isEqualTo("HELD");
        evidence(internal(DELETE, first), "RELEASED", 200);
        assertThat(internal(PUT, first).getStatusCode().value()).isEqualTo(409);
        visible(false);
    }

    @Test
    void draftCannotPublishWithChangedOwnershipRevisionEvenWhenDeviceConditionMatches() {
        id = data(create(), 201).required("id").asText();
        revision++;
        assertThat(call(POST, PUBLIC + "/" + id + "/publish", user, null).getStatusCode().value()).isEqualTo(409);
        visible(false);
    }
}
