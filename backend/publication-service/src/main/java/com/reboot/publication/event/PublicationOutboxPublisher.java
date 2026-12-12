package com.reboot.publication.event;

import com.reboot.publication.repository.OutboxDispatchRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "publication.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class PublicationOutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(PublicationOutboxPublisher.class);

    private final OutboxDispatchRepository outbox;
    private final KafkaTemplate<String, String> kafka;

    public PublicationOutboxPublisher(OutboxDispatchRepository outbox, KafkaTemplate<String, String> kafka) {
        this.outbox = outbox;
        this.kafka = kafka;
    }

    @Scheduled(fixedDelayString = "${publication.outbox.poll-delay-ms:1000}")
    @Transactional
    public void publishNext() {
        var pending = outbox.lockNextPending();
        if (pending.isEmpty()) {
            return;
        }
        var message = pending.get();
        String topic = PublicationEventTopics.ALL_PUBLICATION_EVENTS;
        try {
            kafka.send(topic, message.publicationId().toString(), message.payload())
                    .get(12, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Outbox publication interrupted.", exception);
        } catch (RuntimeException
                 | ExecutionException | TimeoutException exception) {
            outbox.retryLater(message);
            log.warn("Publication event send failed, attempts={}, eventId={}, failure={}",
                    (long) message.attempts() + 1,
                    message.eventId(), exception.getClass().getSimpleName());
            return;
        }
        outbox.markPublished(message, topic);
    }
}
