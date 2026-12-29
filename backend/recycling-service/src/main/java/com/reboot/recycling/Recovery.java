package com.reboot.recycling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "recycling.recovery-enabled", havingValue = "true")
class Recovery {
    private final JdbcTemplate db;
    private final RecyclingService service;
    private final RecyclingStore store;

    Recovery(JdbcTemplate db, RecyclingService service, RecyclingStore store) {
        this.db = db;
        this.service = service;
        this.store = store;
    }

    @Scheduled(fixedDelayString = "${recycling.recovery-poll-ms:1000}")
    void poll() {
        int aborted = store.abortUnconfirmedOperations();
        int retried = store.retryableOperations();
        if (aborted > 0 || retried > 0) Signals.recoveryAttempt(aborted + retried);
    }
}
