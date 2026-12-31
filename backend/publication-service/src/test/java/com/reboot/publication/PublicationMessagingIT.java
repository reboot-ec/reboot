package com.reboot.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Date;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "PUBLICATION_TEST_KAFKA", matches = "(127[.]0[.]0[.]1|localhost):[0-9]+")
class PublicationMessagingIT {
    private static final UUID USER = UUID.randomUUID();
    private static final UUID REPRESENTATIVE = UUID.randomUUID();
    private static final UUID ORG = UUID.randomUUID();
    private static final String SECRET = UUID.randomUUID().toString();
    private static HttpServer server;
    private static volatile String role = "MEMBER";
    private static volatile int identityStatus = 200;
    private static volatile int deviceStatus = 200;
    private static volatile long deviceResponseDelayMillis;
    private static volatile String deviceLifecycleStatus = "ACTIVE";
    private static volatile String deviceCondition = "WORKING";
    private static volatile UUID identityUser = USER;
    private final Set<UUID> deliveredEventIds = ConcurrentHashMap.newKeySet();
    private final Set<UUID> touchedDevices = ConcurrentHashMap.newKeySet();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws IOException {
        PublicationPersistenceIT.localPostgres(properties);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body;
            int status = 200;
            if (path.equals("/api/v1/identity/me")) {
                status = identityStatus;
                body = """
                        {"id":"%s","email":"test@example.invalid","status":"ACTIVE","roles":["USER"],
                         "classificationStatus":"VERIFIED","accountCategory":"%s"}
                        """.formatted(identityUser, REPRESENTATIVE.equals(identityUser) ? "ORGANIZATIONAL" : "INDIVIDUAL");
            } else if (path.equals("/api/v1/organizations/" + ORG + "/members")) {
                body = """
                        [{"organizationId":"%s","userId":"%s","role":"%s","status":"ACTIVE"}]
                        """.formatted(ORG, REPRESENTATIVE, role);
            } else if (path.endsWith("/publication-access")) {
                if (deviceResponseDelayMillis > 0) {
                    try {
                        Thread.sleep(deviceResponseDelayMillis);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Interrupted while delaying the test Device response.", interrupted);
                    }
                }
                status = deviceStatus;
                body = """
                        {"id":"%s","version":4,"ownershipRevision":1,"condition":"%s","status":"%s"}
                        """.formatted(path.split("/")[4], deviceCondition, deviceLifecycleStatus);
            } else {
                status = 404;
                body = "null";
            }
            if (exchange.getRequestHeaders().getFirst("Authorization") == null) {
                status = 401;
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, 0);
            try (var stream = exchange.getResponseBody()) {
                stream.write(("{\"data\":" + body + "}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        });
        server.start();
        for (String service : java.util.List.of("identity", "organization", "device")) {
            properties.add("publication." + service + "-url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
        }
        properties.add("publication.jwt.secret", () -> SECRET);
        properties.add("spring.kafka.bootstrap-servers", () -> System.getenv("PUBLICATION_TEST_KAFKA"));
        properties.add("spring.kafka.consumer.group-id", () -> "publication-test-" + USER);
    }

    @AfterAll
    static void shutdown() {
        server.stop(0);
    }

    @BeforeEach
    void resetServiceResponses() {
        role = "MEMBER";
        identityStatus = 200;
        deviceStatus = 200;
        deviceResponseDelayMillis = 0;
        deviceLifecycleStatus = "ACTIVE";
        deviceCondition = "WORKING";
        identityUser = USER;
        deliveredEventIds.clear();
        touchedDevices.clear();
    }

    @AfterEach
    void removeTestData() {
        jdbc.update("""
                delete from publication_outbox
                where publication_id in (
                    select id from publications where owner_user_id=? or owner_organization_id=?
                )
                """, USER, ORG);
        jdbc.update("delete from publications where owner_user_id=? or owner_organization_id=?", USER, ORG);
        deliveredEventIds.forEach(event -> jdbc.update("delete from consumed_events where event_id=?", event));
        touchedDevices.forEach(device -> jdbc.update("delete from device_observations where device_id=?", device));
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired KafkaTemplate<String, String> kafka;

    private ResponseEntity<JsonNode> post(String suffix, Object body) throws Exception {
        if (body instanceof Map<?, ?> values && values.get("deviceId") instanceof UUID device) {
            touchedDevices.add(device);
        }
        return authenticated(HttpMethod.POST, suffix, identityUser, body);
    }

    private ResponseEntity<JsonNode> get(String suffix, UUID actor) throws Exception {
        return authenticated(HttpMethod.GET, suffix, actor, null);
    }

    private ResponseEntity<JsonNode> authenticated(HttpMethod method, String suffix, UUID actor, Object body)
            throws Exception {
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), new JWTClaimsSet.Builder()
                .subject(actor.toString()).expirationTime(new Date(System.currentTimeMillis() + 60000)).build());
        jwt.sign(new MACSigner(SECRET));
        var headers = new HttpHeaders();
        headers.setBearerAuth(jwt.serialize());
        return http.exchange("/api/v1/publications" + suffix, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private void deliver(UUID event, UUID device, String type, int version) throws Exception {
        deliveredEventIds.add(event);
        touchedDevices.add(device);
        String json = """
                {"eventId":"%s","eventType":"%s","data":{"deviceId":"%s","deviceVersion":%d}}
                """.formatted(event, type, device, version);
        kafka.send(type, device.toString(), json).get(15, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.queryForObject(
                "select count(*) from consumed_events where event_id=?", Integer.class, event) == 1);
    }

    @Test
    void verifiesScopeRechecksOnPublishAndCancelsExactlyOnce() throws Exception {
        identityUser = REPRESENTATIVE;
        UUID device = UUID.randomUUID();
        var body = Map.of("publicationType", "SALE", "deviceId", device, "organizationId", ORG);
        identityStatus = 503;
        assertThat(post("", body).getStatusCode().value()).isEqualTo(503);
        identityStatus = 200;
        assertThat(post("", body).getStatusCode().value()).isEqualTo(403);
        role = "ADMIN";
        var draft = post("", body);
        assertThat(draft.getStatusCode().value()).as("%s", draft.getBody()).isEqualTo(201);
        UUID id = UUID.fromString(draft.getBody().at("/data/id").asText());
        String publish = "/" + id + "/publish";
        deviceStatus = 503;
        assertThat(post(publish, null).getStatusCode().value()).isEqualTo(503);
        deviceStatus = 200;
        assertThat(post(publish, null).getStatusCode().value()).isEqualTo(200);
        UUID closingDevice = UUID.randomUUID();
        identityUser = USER;
        var closingDraft = post("", Map.of("publicationType", "SALE", "deviceId", closingDevice));
        assertThat(closingDraft.getStatusCode().value()).isEqualTo(201);
        UUID closingId = UUID.fromString(closingDraft.getBody().at("/data/id").asText());
        assertThat(post("/" + closingId + "/publish", null).getStatusCode().value()).isEqualTo(200);
        assertThat(post("/" + closingId + "/close", null).getStatusCode().value()).isEqualTo(200);
        deliver(UUID.randomUUID(), device, "device.condition-updated.v1", 3);
        assertThat(status(id)).isEqualTo("PUBLISHED");
        UUID archive = UUID.randomUUID();
        deliver(archive, device, "device.archived.v1", 6);
        deliver(archive, device, "device.archived.v1", 6);
        deliver(UUID.randomUUID(), device, "device.condition-updated.v1", 5);
        assertThat(status(id)).isEqualTo("CANCELLED");
        identityUser = REPRESENTATIVE;
        assertThat(post("", body).getStatusCode().value()).isEqualTo(409);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(jdbc.queryForList(
                    "select topic from publication_outbox where publication_id=? and published_at is not null order by dispatch_order",
                    String.class, id)).containsExactly(
                    "reboot.publication.events.v1", "reboot.publication.events.v1");
            assertThat(jdbc.queryForList(
                    "select topic from publication_outbox where publication_id=? and published_at is not null order by dispatch_order",
                    String.class, closingId)).containsExactly(
                    "reboot.publication.events.v1", "reboot.publication.events.v1");
        });
        assertPublicationEvents(Map.of(
                id, Set.of("publication.published.v1", "publication.cancelled.v1"),
                closingId, Set.of("publication.published.v1", "publication.closed.v1")));
    }

    @Test
    void organizationMembersCanReadButCannotChangePrivateDrafts() throws Exception {
        identityUser = REPRESENTATIVE;
        role = "ADMIN";
        var organizationDraft = post("", Map.of(
                "publicationType", "SALE", "organizationId", ORG));
        assertThat(organizationDraft.getStatusCode().value()).isEqualTo(201);
        UUID organizationPublicationId = UUID.fromString(
                organizationDraft.getBody().at("/data/id").asText());

        role = "MEMBER";
        assertThat(get("/" + organizationPublicationId, REPRESENTATIVE).getStatusCode().value()).isEqualTo(200);
        assertThat(post("/" + organizationPublicationId + "/publish", null).getStatusCode().value())
                .isEqualTo(403);
        assertThat(post("/" + organizationPublicationId + "/cancel", null).getStatusCode().value())
                .isEqualTo(403);

        identityUser = USER;
        var personalDraft = post("", Map.of("publicationType", "DONATION"));
        assertThat(personalDraft.getStatusCode().value()).isEqualTo(201);
        UUID personalPublicationId = UUID.fromString(personalDraft.getBody().at("/data/id").asText());
        identityUser = UUID.randomUUID();
        try {
            assertThat(get("/" + personalPublicationId, identityUser).getStatusCode().value()).isEqualTo(404);
        } finally {
            identityUser = USER;
        }
    }

    @Test
    void refusesToPublishAnIneligibleOrChangedDeviceWithoutCreatingEvents() throws Exception {
        role = "ADMIN";
        UUID device = UUID.randomUUID();
        var draft = post("", Map.of("publicationType", "SALE", "deviceId", device));
        assertThat(draft.getStatusCode().value()).isEqualTo(201);
        UUID id = UUID.fromString(draft.getBody().at("/data/id").asText());

        deviceLifecycleStatus = "ARCHIVED";
        assertThat(post("/" + id + "/publish", null).getStatusCode().value()).isEqualTo(409);
        assertThat(status(id)).isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject(
                "select count(*) from publication_outbox where publication_id=?", Integer.class, id)).isZero();

        deviceLifecycleStatus = "ACTIVE";
        deviceCondition = "DAMAGED";
        assertThat(post("/" + id + "/publish", null).getStatusCode().value()).isEqualTo(409);
        assertThat(status(id)).isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject(
                "select count(*) from publication_outbox where publication_id=?", Integer.class, id)).isZero();

        deviceCondition = "WORKING";
        assertThat(post("/" + id + "/publish", null).getStatusCode().value()).isEqualTo(200);
        assertThat(status(id)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject(
                "select count(*) from publication_outbox where publication_id=?", Integer.class, id)).isOne();
    }

    @Test
    void mapsDeviceReadTimeoutToUnavailableWithoutSavingTheDraft() throws Exception {
        UUID device = UUID.randomUUID();
        deviceResponseDelayMillis = 2500;

        var response = post("", Map.of("publicationType", "SALE", "deviceId", device));

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getBody().at("/error/code").asText()).isEqualTo("DEPENDENCY_UNAVAILABLE");
        assertThat(jdbc.queryForObject(
                "select count(*) from publications where device_id=?", Integer.class, device)).isZero();
    }

    private void assertPublicationEvents(Map<UUID, Set<String>> expected) throws Exception {
        Set<String> expectedEvents = new HashSet<>();
        expected.forEach((publicationId, eventTypes) -> eventTypes.forEach(
                eventType -> expectedEvents.add(publicationId + ":" + eventType)));
        Set<String> receivedEvents = new HashSet<>();
        try (var consumer = new KafkaConsumer<>(Map.<String, Object>of(
                "bootstrap.servers", System.getenv("PUBLICATION_TEST_KAFKA"),
                "group.id", "publication-output-test-" + UUID.randomUUID(),
                "auto.offset.reset", "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(java.util.List.of("reboot.publication.events.v1"));
            var deadline = java.time.Instant.now().plusSeconds(30);
            while (java.time.Instant.now().isBefore(deadline) && !receivedEvents.containsAll(expectedEvents)) {
                for (var record : consumer.poll(Duration.ofSeconds(1))) {
                    String eventKey = record.key();
                    JsonNode event = new com.fasterxml.jackson.databind.ObjectMapper().readTree(record.value());
                    String eventType = event.path("eventType").asText();
                    String keyAndType = eventKey + ":" + eventType;
                    if (expectedEvents.contains(keyAndType)) {
                        assertThat(event.path("data").path("publicationId").asText()).isEqualTo(eventKey);
                        receivedEvents.add(keyAndType);
                    }
                }
            }
        }
        assertThat(receivedEvents).containsExactlyInAnyOrderElementsOf(expectedEvents);
    }

    @Test
    void rejectsMissingOrUnknownDeviceWhenPublishing() throws Exception {
        UUID draftId = null;
        role = "ADMIN";
        try {
            UUID unknownDevice = UUID.randomUUID();
            deviceStatus = 404;
            var invalidDevice = post("", Map.of("publicationType", "SALE", "deviceId", unknownDevice));
            assertThat(invalidDevice.getStatusCode().value()).isEqualTo(404);
            assertThat(jdbc.queryForObject(
                    "select count(*) from publications where device_id=?", Integer.class, unknownDevice)).isZero();

            deviceStatus = 200;
            var draft = post("", Map.of("publicationType", "SALE"));
            assertThat(draft.getStatusCode().value()).isEqualTo(201);
            draftId = UUID.fromString(draft.getBody().at("/data/id").asText());

            assertThat(post("/" + draftId + "/publish", null).getStatusCode().value()).isEqualTo(409);
            assertThat(status(draftId)).isEqualTo("DRAFT");
            assertThat(jdbc.queryForObject(
                    "select count(*) from publication_outbox where publication_id=?",
                    Integer.class, draftId)).isZero();
        } finally {
            if (draftId != null) {
                jdbc.update("delete from publication_outbox where publication_id=?", draftId);
                jdbc.update("delete from publications where id=?", draftId);
            }
            role = "MEMBER";
            deviceStatus = 200;
        }
    }

    @Test
    void sendsMalformedRecordToDltAndProcessesNextRecord() throws Exception {
        String topic = "device.archived.v1";
        UUID device = UUID.randomUUID();
        String invalid = "invalid-" + device;
        kafka.send(topic, device.toString(), invalid).get(15, TimeUnit.SECONDS);
        deliver(UUID.randomUUID(), device, topic, 1);
        try (var consumer = new KafkaConsumer<>(Map.<String, Object>of(
                "bootstrap.servers", System.getenv("PUBLICATION_TEST_KAFKA"),
                "group.id", "dlt-test-" + device, "auto.offset.reset", "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(java.util.List.of("publication.device-events.dlt.v1"));
            var deadline = java.time.Instant.now().plusSeconds(20);
            while (java.time.Instant.now().isBefore(deadline)) {
                for (var record : consumer.poll(Duration.ofSeconds(1))) {
                    if (invalid.equals(record.value())) {
                        assertThat(record.key()).isEqualTo(device.toString());
                        return;
                    }
                }
            }
            org.junit.jupiter.api.Assertions.fail("Missing dead letter");
        }
    }

    private String status(UUID id) {
        return jdbc.queryForObject("select status from publications where id=?", String.class, id);
    }
}
