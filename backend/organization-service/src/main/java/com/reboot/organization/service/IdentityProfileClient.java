package com.reboot.organization.service;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Component
public class IdentityProfileClient {
    private final RestTemplate http;
    private final URI profileUrl;
    private final CircuitBreaker circuit;
    private final Retry retry;

    public IdentityProfileClient(@Value("${organization.oidc.identity-base-url:}") String identityBaseUrl,
                                 CircuitBreaker identityProfileCircuitBreaker, Retry identityProfileRetry) {
        URI identityBase = URI.create(identityBaseUrl.isBlank() ? "https://unconfigured.invalid" : identityBaseUrl);
        Assert.isTrue(("https".equals(identityBase.getScheme()) || ("http".equals(identityBase.getScheme())
                        && java.util.Set.of("localhost", "127.0.0.1", "identity-service").contains(identityBase.getHost())))
                        && identityBase.getHost() != null && identityBase.getUserInfo() == null
                        && identityBase.getQuery() == null && identityBase.getFragment() == null
                        && (identityBase.getPath().isEmpty() || "/".equals(identityBase.getPath())),
                "Identity base URL must be an HTTP(S) origin.");
        profileUrl = identityBase.resolve("/api/v1/identity/me");
        circuit = identityProfileCircuitBreaker;
        retry = identityProfileRetry;

        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var requests = new JdkClientHttpRequestFactory(client);
        requests.setReadTimeout(Duration.ofSeconds(2));
        http = new RestTemplate(requests);
    }

    public IdentityProfile resolve(String accessToken) {
        if ("unconfigured.invalid".equals(profileUrl.getHost())) throw new RestClientException("Identity not configured");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);
        String requestId = MDC.get("requestId");
        if (requestId != null) headers.set("X-Request-Id", requestId);
        HttpEntity<Void> request = new HttpEntity<>(headers);

        long start = System.nanoTime();
        try {
            return circuit.executeSupplier(() -> retry.executeSupplier(() -> fetchProfile(request)));
        } catch (org.springframework.web.client.HttpClientErrorException rejected) {
            throw rejected;
        } catch (RuntimeException failure) {
            com.reboot.organization.CategorySignals.record("dependency", "error", "identity");
            throw failure;
        } finally {
            io.micrometer.core.instrument.Metrics.timer("reboot.verification.latency", "dependency", "identity")
                    .record(System.nanoTime() - start, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    private IdentityProfile fetchProfile(HttpEntity<Void> request) {
        var response = http.exchange(profileUrl, HttpMethod.GET, request, IdentityResponse.class);
        IdentityResponse body = response.getBody();
        IdentityProfile profile = body == null ? null : body.data();
        if (!response.getStatusCode().is2xxSuccessful() || profile == null || profile.id() == null
                || profile.email() == null || profile.status() == null || profile.roles() == null
                || profile.roles().stream().anyMatch(role -> role == null || role.isBlank())) {
            throw new RestClientException("Identity returned an invalid profile.");
        }
        return profile;
    }

    private record IdentityResponse(IdentityProfile data) {}

    public record IdentityProfile(UUID id, String email, String status, List<String> roles, String classificationStatus, String accountCategory) {}
}
