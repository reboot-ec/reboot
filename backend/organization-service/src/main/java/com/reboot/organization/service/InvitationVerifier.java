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
    private final boolean allowPrivateHttp;
    private final String trustedOrigin;

    public InvitationVerifier(@Value("${invitation.identity-base-url:${organization.oidc.identity-base-url:}}") String identity,
                              @Value("${invitation.issuer:}") String issuer,
                              @Value("${invitation.client-id:}") String client,
                              @Value("${invitation.client-secret:}") String secret,
                              @Value("${invitation.allow-private-http:false}") boolean allowPrivateHttp,
                              @Value("${invitation.trusted-origin:}") String trustedOrigin) {
        this.identity = identity;
        this.issuer = issuer;
        this.client = client;
        this.secret = secret;
        this.allowPrivateHttp = allowPrivateHttp;
        this.trustedOrigin = trustedOrigin;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(1)).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofSeconds(2));
        http = new RestTemplate(factory);
    }

    public void requireEligible(UUID target) {
        boolean eligible;
        long start = System.nanoTime();
        try {
            URI origin = URI.create(identity);
            boolean pinned = !trustedOrigin.isBlank() && identity.equals(trustedOrigin);
            boolean privateHttp = allowPrivateHttp && pinned && "http".equals(origin.getScheme())
                    && origin.getHost() != null && origin.getHost().startsWith("internal-")
                    && origin.getHost().endsWith(".elb.amazonaws.com") && origin.getPort() == -1;
            if ((!trustedOrigin.isBlank() && !pinned) || (!privateHttp && !"https".equals(origin.getScheme()))
                    || origin.getHost() == null || origin.getRawUserInfo() != null || origin.getRawQuery() != null
                    || origin.getRawFragment() != null || !java.util.Set.of("", "/").contains(origin.getRawPath())) {
                throw new IllegalStateException();
            }
            URI tokenEndpoint = URI.create(issuer.replaceFirst("/$", "") + "/protocol/openid-connect/token");
            if (!"https".equals(tokenEndpoint.getScheme()) || tokenEndpoint.getHost() == null
                    || tokenEndpoint.getRawUserInfo() != null || tokenEndpoint.getRawQuery() != null
                    || tokenEndpoint.getRawFragment() != null) throw new IllegalStateException();
            var form = new LinkedMultiValueMap<String, String>();
            form.add("grant_type", "client_credentials");
            form.add("scope", "invitation:verify");
            var auth = new HttpHeaders();
            auth.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            if (client.isBlank() || secret.isBlank()) throw new IllegalStateException();
            auth.setBasicAuth(client, secret);
            var token = post(tokenEndpoint, new HttpEntity<>(form, auth));
            if (!token.path("access_token").isTextual() || token.path("access_token").asText().isBlank()) {
                throw new IllegalStateException();
            }
            var headers = new HttpHeaders();
            headers.setBearerAuth(token.get("access_token").asText());
            if (MDC.get("requestId") != null) headers.set("X-Request-Id", MDC.get("requestId"));
            var result = post(origin.resolve("/api/v1/internal/invitation-eligibility"),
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

    private JsonNode post(URI uri, HttpEntity<?> request) {
        var response = http.postForEntity(uri, request, JsonNode.class);
        if (response.getStatusCode().value() != 200 || response.getBody() == null) throw new IllegalStateException();
        return response.getBody();
    }
}
