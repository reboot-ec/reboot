package com.reboot.device.event;

import com.reboot.device.repository.OutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "device.outbox.enabled", havingValue = "true", matchIfMissing = true)
public class DeviceOutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(DeviceOutboxPublisher.class);

    private final OutboxRepository outbox;
    private final KafkaTemplate<String, String> kafka;

    public DeviceOutboxPublisher(OutboxRepository outbox, KafkaTemplate<String, String> kafka) {
        this.outbox = outbox;
        this.kafka = kafka;
    }

    @Scheduled(fixedDelayString = "${device.outbox.poll-delay-ms:1000}")
    @Transactional
    public void publishNext() {
        var pending = outbox.lockNextPending();
        if (pending.isEmpty()) {
            return;
        }
        var message = pending.get();
        try {
            kafka.send(message.topic(), message.deviceId().toString(), message.payload())
                    .get(12, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Outbox publication interrupted.", exception);
        } catch (KafkaException | org.apache.kafka.common.KafkaException
                 | ExecutionException | TimeoutException exception) {
            outbox.retryLater(message);
            log.warn("Device event publication failed, eventId={}, failure={}",
                    message.eventId(), exception.getClass().getSimpleName());
            return;
        }
        outbox.markPublished(message);
    }
}
