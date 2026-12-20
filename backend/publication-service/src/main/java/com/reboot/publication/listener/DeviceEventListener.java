package com.reboot.publication.listener;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reboot.publication.service.impl.PublicationServiceImpl;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.stereotype.Component;
import org.apache.kafka.common.TopicPartition;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

import java.util.UUID;

@Component
@ConditionalOnProperty(name = "publication.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class DeviceEventListener {
    private final ObjectMapper mapper;
    private final PublicationServiceImpl publications;

    private final org.springframework.kafka.config.KafkaListenerEndpointRegistry registry;

    public DeviceEventListener(ObjectMapper mapper, PublicationServiceImpl publications,
                               org.springframework.kafka.config.KafkaListenerEndpointRegistry registry) {
        this.registry = registry;
        this.mapper = mapper;
        this.publications = publications;
    }

    @Bean
    static DefaultErrorHandler deviceFailures(KafkaTemplate<String, String> kafka) {
        var recoverer = new DeadLetterPublishingRecoverer(kafka,
                (record, failure) -> new TopicPartition("publication.device-events.dlt.v1", -1));
        recoverer.setFailIfSendResultIsError(true);
        var backoff = new ExponentialBackOffWithMaxRetries(3);
        backoff.setInitialInterval(1000);
        backoff.setMultiplier(2);
        var handler = new DefaultErrorHandler(recoverer, backoff);
        handler.setResetStateOnExceptionChange(false);
        handler.addNotRetryableExceptions(JsonProcessingException.class, IllegalArgumentException.class);
        return handler;
    }

    // DNS for an optional broker may be unavailable during HTTP startup.
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 15000)
    public void ensureStarted() {
        var container = registry.getListenerContainer("publication-device-events");
        if (container != null && !container.isRunning()) {
            try {
                container.start();
            } catch (RuntimeException failure) {
                org.slf4j.LoggerFactory.getLogger(DeviceEventListener.class)
                        .warn("Kafka consumer startup failed, retrying: {}", failure.getClass().getSimpleName());
            }
        }
    }

    @KafkaListener(id = "publication-device-events", idIsGroup = false, autoStartup = "false", topics = {"device.archived.v1", "device.condition-updated.v1"})
    public void receive(ConsumerRecord<String, String> record) throws JsonProcessingException {
        var event = mapper.readTree(record.value());
        var data = event.path("data");
        var version = data.path("deviceVersion");
        UUID deviceId = UUID.fromString(data.path("deviceId").asText());
        if (!record.topic().equals(event.path("eventType").asText())
                || !deviceId.toString().equals(record.key())
                || !version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() < 0) {
            throw new IllegalArgumentException("Invalid Device lifecycle event.");
        }
        publications.invalidateDevice(UUID.fromString(event.path("eventId").asText()),
                record.topic(), deviceId, version.longValue());
    }
}
