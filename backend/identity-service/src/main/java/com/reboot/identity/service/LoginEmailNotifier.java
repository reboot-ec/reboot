package com.reboot.identity.service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

@Component
public class LoginEmailNotifier {

    private static final Logger log = LoggerFactory.getLogger(LoginEmailNotifier.class);

    private final RestTemplate restTemplate;
    private final boolean enabled;
    private final String webhookUrl;
    private final String webhookKey;
    private final Executor executor;
    private final CircuitBreaker circuitBreaker;
    private final JdbcTemplate jdbc;

    public LoginEmailNotifier(
            RestTemplateBuilder builder,
            @Qualifier("loginNotificationExecutor") Executor executor,
            @Qualifier("loginWebhookCircuitBreaker") CircuitBreaker circuitBreaker,
            JdbcTemplate jdbc,
            @Value("${n8n.login-webhook.enabled}") boolean enabled,
            @Value("${n8n.login-webhook.url}") String webhookUrl,
            @Value("${n8n.login-webhook.key}") String webhookKey) {
        this.restTemplate = builder
                .setConnectTimeout(Duration.ofSeconds(1))
                .setReadTimeout(Duration.ofSeconds(2))
                .build();
        this.enabled = enabled;
        this.webhookUrl = webhookUrl;
        this.webhookKey = webhookKey;
        this.executor = executor;
        this.circuitBreaker = circuitBreaker;
        this.jdbc = jdbc;
        circuitBreaker.getEventPublisher().onStateTransition(event ->
                log.info("Login email webhook circuit: {}", event.getStateTransition()));
    }

    public void notifyLogin(String email, String fullName, String clientType) {
        if (!enabled) {
            return;
        }

        Runnable notification = () -> submit(() -> send(email, fullName, clientType));
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    notification.run();
                }
            });
        } else {
            notification.run();
        }
    }

    public void notifyOidcSession(String issuer, String sessionId, String email, String fullName) {
        if (!enabled || !StringUtils.hasText(sessionId)) {
            return;
        }

        submit(() -> {
            int inserted = jdbc.update("""
                    INSERT INTO oidc_login_notifications (issuer, session_id)
                    VALUES (?, ?)
                    ON CONFLICT (issuer, session_id) DO NOTHING
                    """, issuer, sessionId);
            if (inserted == 1) {
                send(email, fullName, "No indicado");
            }
        });
    }

    private void submit(Runnable delivery) {
        try {
            executor.execute(() -> {
                try {
                    delivery.run();
                } catch (CallNotPermittedException ex) {
                    log.debug("Login email webhook skipped because the circuit is open");
                } catch (RuntimeException ex) {
                    log.warn("Login email notification failed ({})", ex.getClass().getSimpleName());
                }
            });
        } catch (RejectedExecutionException ex) {
            log.warn("Login email notification skipped because the delivery queue is full");
        }
    }

    private void send(String email, String fullName, String clientType) {
        circuitBreaker.executeRunnable(() -> {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            if (!webhookKey.isBlank()) {
                headers.set("X-Reboot-Webhook-Key", webhookKey);
            }

            Map<String, String> payload = new LinkedHashMap<>();
            payload.put("email", email);
            payload.put("fullName", fullName);
            payload.put("clientType", clientType);
            payload.put("timestamp", Instant.now().toString());

            var response = restTemplate.postForEntity(webhookUrl, new HttpEntity<>(payload, headers), Void.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new IllegalStateException("Login email webhook did not return a successful status");
            }
        });
    }
}
