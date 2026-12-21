package com.reboot.organization.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.reboot.organization.CategorySignals;
import com.reboot.organization.exception.ApiException;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestTemplate;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

@Component
public class InvitationVerifier {
    private final RestTemplate http;
    private final String identity;
    private final String issuer;
    private final String client;
    private final String secret;

    public InvitationVerifier(@Value("${organization.oidc.identity-base-url:}") String identity,
                              @Value("${invitation.issuer:}") String issuer,
                              @Value("${invitation.client-id:}") String client,
                              @Value("${invitation.client-secret:}") String secret) {
        this.identity = identity;
        this.issuer = issuer;
        this.client = client;
        this.secret = secret;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(1)).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofSeconds(2));
        http = new RestTemplate(factory);
    }

    public void requireEligible(UUID target) {
        boolean eligible;
        long start = System.nanoTime();
        try {
            var form = new LinkedMultiValueMap<String, String>();
            form.add("grant_type", "client_credentials");
            form.add("scope", "invitation:verify");
            var auth = new HttpHeaders();
            auth.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            if (client.isBlank() || secret.isBlank()) throw new IllegalStateException();
            auth.setBasicAuth(client, secret);
            var token = post(issuer, "/protocol/openid-connect/token", new HttpEntity<>(form, auth));
            if (!token.path("access_token").isTextual() || token.path("access_token").asText().isBlank()) {
                throw new IllegalStateException();
            }
            var headers = new HttpHeaders();
            headers.setBearerAuth(token.get("access_token").asText());
            if (MDC.get("requestId") != null) headers.set("X-Request-Id", MDC.get("requestId"));
            var result = post(identity, "/api/v1/internal/invitation-eligibility",
                    new HttpEntity<>(Map.of("targetUserId", target), headers));
            if (!result.path("eligible").isBoolean() || result.size() != 1) throw new IllegalStateException();
            eligible = result.get("eligible").booleanValue();
        } catch (RuntimeException failure) {
            Throwable cause = org.springframework.core.NestedExceptionUtils.getMostSpecificCause(failure);
            boolean timeout = cause instanceof java.net.http.HttpTimeoutException
                    || cause instanceof java.net.SocketTimeoutException;
            CategorySignals.record("invitation", "error", timeout ? "timeout" : "workload_verification");
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE", "Verification unavailable.");
        } finally {
            io.micrometer.core.instrument.Metrics.timer("reboot.verification.latency", "dependency", "invitation")
                    .record(System.nanoTime() - start, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
        CategorySignals.record("invitation", eligible ? "allow" : "deny", "eligibility");
        if (!eligible) throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access is forbidden.");
    }

    private JsonNode post(String base, String path, HttpEntity<?> request) {
        var uri = URI.create(base.replaceFirst("/$", "") + path);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null) throw new IllegalStateException();
        var response = http.postForEntity(uri, request, JsonNode.class);
        if (response.getStatusCode().value() != 200 || response.getBody() == null) throw new IllegalStateException();
        return response.getBody();
    }
}
