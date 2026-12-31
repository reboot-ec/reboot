package com.reboot.identity.service;

import com.reboot.identity.CategorySignals;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.stream.Collectors;

/** Offline operator only. Input is a reviewed manifest, never end-user requests. */
@Component
@Profile("classification-review")
public class LegacyReconciliation {
    public record Decision(UUID id, String expected, String outcome, String category,
                           String reviewer, String evidence) {}
    public enum Result { READY, APPLIED, REPLAY, STALE, INVALID, ERROR }
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;

    public LegacyReconciliation(JdbcTemplate db, TransactionTemplate transactions) {
        this.db = db;
        this.transactions = transactions;
    }

    public Map<UUID, Result> run(List<Decision> decisions, boolean preview) {
        var counts = decisions.stream().collect(Collectors.groupingBy(Decision::id, Collectors.counting()));
        Map<UUID, Result> results = new LinkedHashMap<>();
        for (var decision : decisions) {
            Result result;
            try {
                result = counts.get(decision.id()) != 1 ? Result.INVALID :
                        transactions.execute(tx -> review(decision, preview));
            } catch (org.springframework.dao.DataAccessException failure) {
                result = Result.ERROR;
            }
            results.put(decision.id(), result);
            CategorySignals.record(preview ? "preview" : "review", result.name(),
                    "CONFLICT".equals(decision.outcome()) ? "conflict" : "classification");
        }
        return results;
    }

    private Result review(Decision d, boolean preview) {
        if (d.reviewer() == null || d.reviewer().isBlank() || d.evidence() == null || d.evidence().isBlank()
                || !("PENDING".equals(d.expected()) || "CONFLICT".equals(d.expected()))
                || !("VERIFIED".equals(d.outcome()) && ("INDIVIDUAL".equals(d.category())
                    || "ORGANIZATIONAL".equals(d.category()))
                    || "CONFLICT".equals(d.outcome()) && "PENDING".equals(d.expected()) && d.category() == null)) {
            return Result.INVALID;
        }
        var states = db.queryForList("""
                SELECT classification_status FROM users WHERE id = ? AND NOT first_selection_eligible FOR UPDATE
                """, String.class, d.id());
        if (states.isEmpty()) return Result.STALE;
        var prior = db.query("""
                SELECT prior_state, outcome, category, reviewer FROM classification_reviews
                WHERE user_id = ? AND evidence_reference = ?
                """, (row, index) -> d.expected().equals(row.getString(1)) && d.outcome().equals(row.getString(2))
                        && Objects.equals(d.category(), row.getString(3)) && d.reviewer().equals(row.getString(4)),
                d.id(), d.evidence());
        if (!prior.isEmpty()) return prior.get(0) ? Result.REPLAY : Result.STALE;
        if (!states.get(0).equals(d.expected())) return Result.STALE;
        if (preview) return Result.READY;
        db.update("UPDATE users SET classification_status = ?, account_category = ?, updated_at = now() WHERE id = ?",
                d.outcome(), d.category(), d.id());
        db.update("""
                INSERT INTO classification_reviews(user_id, evidence_reference, reviewer, prior_state, outcome, category)
                VALUES (?, ?, ?, ?, ?, ?)
                """, d.id(), d.evidence(), d.reviewer(), d.expected(), d.outcome(), d.category());
        return Result.APPLIED;
    }
}
