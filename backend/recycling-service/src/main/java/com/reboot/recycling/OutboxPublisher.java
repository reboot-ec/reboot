package com.reboot.recycling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@ConditionalOnProperty(name = "recycling.outbox-enabled", havingValue = "true")
class OutboxPublisher {
    private final JdbcTemplate db;
    private final KafkaTemplate<String, String> kafka;

    OutboxPublisher(JdbcTemplate db, KafkaTemplate<String, String> kafka) {
        this.db = db;
        this.kafka = kafka;
    }

    record Message(UUID event, UUID aggregate, String payload, int attempts) {}

    Message claim(UUID lease) {
        throw new UnsupportedOperationException("RED: recycling outbox claiming is not implemented");
    }

    @Scheduled(fixedDelayString = "${recycling.outbox-poll-ms:500}")
    void publish() {
        throw new UnsupportedOperationException("RED: recycling outbox publication is not implemented");
    }
}
