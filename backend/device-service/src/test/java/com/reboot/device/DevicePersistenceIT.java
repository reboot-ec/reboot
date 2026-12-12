package com.reboot.device;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reboot.device.model.Device;
import com.reboot.device.model.DeviceChangeType;
import com.reboot.device.model.DeviceCondition;
import com.reboot.device.model.DeviceHistory;
import com.reboot.device.model.DeviceStatus;
import com.reboot.device.repository.DeviceHistoryRepository;
import com.reboot.device.repository.DeviceRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DevicePersistenceIT {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DeviceRepository devices;

    @Autowired
    private DeviceHistoryRepository history;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private TestRestTemplate http;

    @DynamicPropertySource
    static void localPostgres(DynamicPropertyRegistry registry) {
        String url = System.getenv("DEVICE_TEST_JDBC_URL");
        if (!DeviceTestJdbcUrl.isLocal(url)) {
            throw new IllegalStateException("Set DEVICE_TEST_JDBC_URL to the loopback Device PostgreSQL test database");
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> requiredEnvironment("DEVICE_TEST_DB_USER"));
        registry.add("spring.datasource.password", () -> requiredEnvironment("DEVICE_TEST_DB_PASSWORD"));
    }

    @Test
    void postgresSchemaWasCreatedByFlywayUsingAnApplicationRole() {
        assertThat(jdbc.queryForObject("select current_database()", String.class)).isEqualTo("device_db");
        assertThat(jdbc.queryForObject("select rolname from pg_roles where rolname = current_user "
                + "and not (rolsuper or rolcreatedb or rolcreaterole)", String.class))
                .isEqualTo(requiredEnvironment("DEVICE_TEST_DB_USER"));
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where version = '1' and success",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                select count(*) from information_schema.tables
                where table_schema = 'public' and table_name in ('devices', 'device_history')
                """, Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForList("""
                select indexname from pg_indexes where schemaname = 'public' and tablename = 'devices'
                    and indexdef like '%WHERE%IS NOT NULL%'
                """, String.class))
                .containsExactlyInAnyOrder("devices_user_scope_idx", "devices_organization_scope_idx");
    }

    @Test
    @Transactional
    void persistsBothOwnerScopesAndReadsVersionedHistory() throws Exception {
        UUID user = UUID.randomUUID();
        UUID organization = UUID.randomUUID();
        Device personal = devices.saveAndFlush(new Device(user, null, "Laptop"));
        Device shared = new Device(null, organization, "Monitor");
        shared.setCondition(DeviceCondition.WORKING);
        devices.saveAndFlush(shared);

        OffsetDateTime occurredAt = OffsetDateTime.now(ZoneOffset.UTC).withNano(0);
        var changes = json.readTree("""
                {"fields":["deviceType","condition","status"]}
                """);
        history.saveAndFlush(new DeviceHistory(personal, DeviceChangeType.CREATED, user, changes, occurredAt));
        assertThat(personal.getVersion()).isZero();
        assertThat(personal.getCreatedAt()).isNotNull();
        assertThat(personal.getUpdatedAt()).isNotNull();

        personal.setCondition(DeviceCondition.WORKING);
        devices.flush();
        assertThat(personal.getVersion()).isEqualTo(1L);
        var transition = json.readTree("""
                {"fields":["condition"],"previous":"UNKNOWN","current":"WORKING"}
                """);
        history.saveAndFlush(new DeviceHistory(personal, DeviceChangeType.CONDITION_CHANGED, user,
                transition, occurredAt));
        entityManager.clear();

        assertThat(devices.findByIdAndOwnerUserId(personal.getId(), user)).isPresent();
        assertThat(devices.findByIdAndOwnerUserId(personal.getId(), UUID.randomUUID())).isEmpty();
        assertThat(devices.findByIdAndOwnerUserId(shared.getId(), null)).isEmpty();
        assertThat(devices.findByIdAndOwnerOrganizationId(shared.getId(), organization)).isPresent();
        assertThat(devices.findPersonalDevices(user, DeviceStatus.ACTIVE, null, PageRequest.of(0, 1)))
                .extracting(Device::getId).containsExactly(personal.getId());
        assertThat(devices.findPersonalDevices(user, DeviceStatus.ACTIVE, DeviceCondition.UNKNOWN, PageRequest.of(0, 1)))
                .isEmpty();
        assertThat(devices.findOrganizationDevices(organization, DeviceStatus.ACTIVE, null, PageRequest.of(0, 1)))
                .extracting(Device::getId).containsExactly(shared.getId());
        assertThat(devices.findOrganizationDevices(organization, DeviceStatus.ACTIVE, DeviceCondition.WORKING,
                PageRequest.of(0, 1))).extracting(Device::getId).containsExactly(shared.getId());
        assertThat(devices.findOrganizationDevices(organization, DeviceStatus.ACTIVE, DeviceCondition.UNKNOWN,
                PageRequest.of(0, 1))).isEmpty();
        var entries = history.findPersonalHistory(personal.getId(), user, PageRequest.of(0, 10));
        assertThat(entries).extracting(entry -> entry.getId().getDeviceVersion()).containsExactly(1L, 0L);
        assertThat(entries.getContent().get(0).getChangedFields()).isEqualTo(transition);
        assertThat(entries.getContent().get(1).getOccurredAt()).isEqualTo(occurredAt);
        assertThat(history.findPersonalHistory(personal.getId(), UUID.randomUUID(), PageRequest.of(0, 10))).isEmpty();
        assertThat(history.findOrganizationHistory(personal.getId(), organization, PageRequest.of(0, 10))).isEmpty();
    }

    @Test
    void rejectsMissingHistoryActorBeforePersistence() {
        Device device = new Device(UUID.randomUUID(), null, "Laptop");
        var changes = json.createObjectNode();
        changes.putArray("fields").add("deviceType");
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        assertThatNullPointerException()
                .isThrownBy(() -> new DeviceHistory(device, DeviceChangeType.CREATED, null, changes, now))
                .withMessage("actorUserId must not be null");
    }

    @Test
    @Transactional
    void rejectsDuplicateHistoryEntryForTheSameVersion() {
        UUID user = UUID.randomUUID();
        Device device = devices.saveAndFlush(new Device(user, null, "Laptop"));
        var changes = json.createObjectNode();
        changes.putArray("fields").add("deviceType");
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        history.saveAndFlush(new DeviceHistory(device, DeviceChangeType.CREATED, user, changes, now));
        entityManager.clear();
        Device persisted = devices.getReferenceById(device.getId());

        assertThat(catchThrowableOfType(() -> history.saveAndFlush(
                new DeviceHistory(persisted, DeviceChangeType.CREATED, user, changes, now)),
                DataIntegrityViolationException.class)).isNotNull();
    }

    @Test
    @Transactional
    void rejectsStaleVersionOnFlush() {
        Device device = devices.saveAndFlush(new Device(UUID.randomUUID(), null, "Laptop"));
        jdbc.update("update devices set version = version + 1 where id = ?", device.getId());
        device.setDescription("Concurrent change");
        assertThat(catchThrowableOfType(devices::flush, OptimisticLockingFailureException.class)).isNotNull();
    }

    @Test
    void enforcesOwnershipCatalogsAndNonNegativeVersions() {
        String insert = """
                insert into devices (id, owner_user_id, owner_organization_id, device_type, condition, status,
                                     version, created_at, updated_at)
                values (?, ?, ?, 'Laptop', ?, ?, ?, now(), now())
                """;
        assertSqlState("23514", insert, UUID.randomUUID(), null, null, "UNKNOWN", "ACTIVE", 0);
        assertSqlState("23514", insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "UNKNOWN", "ACTIVE", 0);
        assertSqlState("23514", insert, UUID.randomUUID(), UUID.randomUUID(), null, "INVALID", "ACTIVE", 0);
        assertSqlState("23514", insert, UUID.randomUUID(), UUID.randomUUID(), null, "UNKNOWN", "INVALID", 0);
        assertSqlState("23514", insert, UUID.randomUUID(), UUID.randomUUID(), null, "UNKNOWN", "ACTIVE", -1);
    }

    @Test
    void enforcesHistoryForeignKeyAndJsonShape() {
        String insert = """
                insert into device_history (device_id, device_version, change_type, actor_user_id,
                                            changed_fields, occurred_at)
                values (?, 0, 'CREATED', ?, cast(? as jsonb), now())
                """;
        assertSqlState("23503", insert, UUID.randomUUID(), UUID.randomUUID(), "{\"fields\":[]}");
        assertSqlState("23514", insert, UUID.randomUUID(), UUID.randomUUID(), "{}");
        assertSqlState("23502", insert, UUID.randomUUID(), null, "{\"fields\":[]}");
    }

    @Test
    void omitsRejectedRowValuesFromJdbcErrorDetails() {
        String serial = "synthetic-serial-for-error-check";
        var failure = catchThrowableOfType(() -> jdbc.update("""
                insert into devices (id, device_type, serial_number, created_at, updated_at)
                values (?, 'Laptop', ?, now(), now())
                """, UUID.randomUUID(), serial), DataIntegrityViolationException.class);
        assertThat(failure).isNotNull();
        assertThat(failure.getMostSpecificCause().getMessage()).doesNotContain(serial);
    }

    @Test
    void servesHealthAndKeepsOtherPathsClosed() {
        for (String path : new String[]{"/actuator/health", "/actuator/health/readiness", "/actuator/health/liveness"}) {
            var response = http.getForEntity(path, JsonNode.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode body = response.getBody();
            assertThat(body).isNotNull();
            assertThat(body.path("status").asText()).isEqualTo("UP");
            assertThat(body.has("details")).isFalse();
            assertThat(body.has("components")).isFalse();
        }
        assertThat(http.getForEntity("/actuator/env", String.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(http.getForEntity("/api/v1/devices", String.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private void assertSqlState(String expectedState, String sql, Object... arguments) {
        var failure = catchThrowableOfType(() -> jdbc.update(sql, arguments), DataIntegrityViolationException.class);
        assertThat(failure).isNotNull();
        assertThat(failure.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                sqlException -> assertThat(sqlException.getSQLState()).isEqualTo(expectedState));
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Set " + name + " for Device integration tests");
        }
        return value;
    }
}
