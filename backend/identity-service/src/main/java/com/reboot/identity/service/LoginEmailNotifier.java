package com.reboot.identity.service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

@Component
public class LoginEmailNotifier {

    private static final Logger log = LoggerFactory.getLogger(LoginEmailNotifier.class);

    private final RestTemplate restTemplate;
    private final boolean enabled;
    private final String webhookUrl;
    private final String webhookKey;

    public LoginEmailNotifier(
            RestTemplateBuilder builder,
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
    }

    public void notifyLogin(String email, String fullName, String clientType) {
        if (!enabled) {
            return;
        }

        try {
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
                log.warn("Login email webhook returned HTTP {}", response.getStatusCode().value());
            }
        } catch (RuntimeException ex) {
            log.warn("Login email webhook failed ({})", ex.getClass().getSimpleName());
        }
    }
}
