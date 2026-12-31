package com.reboot.identity;

import com.reboot.identity.service.LegacyReconciliation;
import com.reboot.identity.service.LegacyReconciliation.Decision;
import com.reboot.identity.service.LegacyReconciliationRunner;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.reboot.identity.service.LegacyReconciliation.Result.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "GITHUB_ACTIONS", matches = "true")
@EnabledIfEnvironmentVariable(named = "IDENTITY_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/identity_db.*")
class IdentityMigrationIntegrationTest {
    @Test
    void upgradesLegacyRowsAndAppliesOnlyReviewedDecisions(@TempDir Path dir) throws Exception {
        var source = new DriverManagerDataSource(System.getenv("IDENTITY_TEST_JDBC_URL"),
                System.getenv("IDENTITY_TEST_DB_USER"), System.getenv("IDENTITY_TEST_DB_PASSWORD"));
        var db = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).target("8").load().migrate();
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO users(id,email,username,full_name,password_hash) VALUES (?, 'u@example.test','u','User','fixture')", id);
        Flyway.configure().dataSource(source).load().migrate();
        assertEquals("PENDING", db.queryForObject("SELECT classification_status FROM users WHERE id=? AND NOT first_selection_eligible", String.class, id));
        assertThrows(DataIntegrityViolationException.class,
                () -> db.update("UPDATE users SET account_category='INDIVIDUAL' WHERE id=?", id));

        var review = new LegacyReconciliation(db, new TransactionTemplate(new DataSourceTransactionManager(source)));
        var runner = new LegacyReconciliationRunner(review);
        Path manifest = Files.writeString(dir.resolve("review.json"), """
                [{"id":"%s","expected":"PENDING","outcome":"CONFLICT","category":null,
                  "reviewer":"operator","evidence":"case-1"}]
                """.formatted(id));
        String input = "--manifest=" + manifest;
        assertThrows(IllegalArgumentException.class, () -> runner.run(input, "--apply=false"));
        runner.run(input);
        assertEquals(0, db.queryForObject("SELECT count(*) FROM classification_reviews", Integer.class));
        runner.run(input, "--apply");
        runner.run(input, "--apply");
        assertEquals(1, db.queryForObject("SELECT count(*) FROM classification_reviews", Integer.class));
        var stale = new Decision(id, "PENDING", "VERIFIED", "INDIVIDUAL", "operator", "case-2");
        assertEquals(STALE, review.run(List.of(stale), false).get(id));
        var resolved = new Decision(id, "CONFLICT", "VERIFIED", "INDIVIDUAL", "operator", "case-2");
        assertEquals(APPLIED, review.run(List.of(resolved), false).get(id));
        assertEquals(REPLAY, review.run(List.of(resolved), false).get(id));
        assertEquals("fixture", db.queryForObject("SELECT password_hash FROM users WHERE id=? AND account_category='INDIVIDUAL'", String.class, id));
    }
}
