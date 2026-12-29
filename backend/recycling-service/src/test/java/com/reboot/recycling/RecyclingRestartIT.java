package com.reboot.recycling;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(properties = {
        "recycling.outbox-enabled=true",
        "recycling.recovery-enabled=true",
        "spring.kafka.bootstrap-servers=${RECYCLING_TEST_KAFKA:localhost:9092}"
})
class RecyclingRestartIT {
    @Autowired JdbcTemplate db;
    @Autowired Flyway flyway;
    @Autowired Recovery recovery;
    @Autowired OutboxPublisher publisher;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        String url = System.getenv("RECYCLING_TEST_JDBC_URL");
        if (url == null || !url.matches("jdbc:postgresql://(127[.]0[.]0[.]1|localhost):[0-9]+/recycling_db([?]sslmode=disable)?")) {
            throw new IllegalStateException("Use a loopback recycling_db test database");
        }
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.hikari.data-source-properties.sslmode", () -> "disable");
        properties.add("spring.datasource.username", () -> System.getenv("RECYCLING_TEST_DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("RECYCLING_TEST_DB_PASSWORD"));
    }

    @Test
    void restartReconcilesOutboxHeadAndPendingOperations() {
        assertEquals(0, flyway.info().pending().length);
        assertThrows(UnsupportedOperationException.class, () -> recovery.poll());
        assertThrows(UnsupportedOperationException.class, () -> publisher.publish());
    }
}
