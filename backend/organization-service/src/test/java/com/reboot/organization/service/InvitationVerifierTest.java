package com.reboot.organization.service;

import com.reboot.organization.exception.ApiException;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpTimeoutException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class InvitationVerifierTest {
    private static final String INTERNAL = "http://internal-reboot-123.us-east-1.elb.amazonaws.com";

    @Test
    void rejectsUnapprovedHttpBeforeSendingCredentials() {
        for (var verifier : java.util.List.of(
                new InvitationVerifier(INTERNAL, "https://issuer.test", "organization", "fixture", false, INTERNAL),
                new InvitationVerifier(INTERNAL, "http://issuer.test", "organization", "fixture", true, INTERNAL),
                new InvitationVerifier(INTERNAL.replace("123", "456"), "https://issuer.test", "organization", "fixture", true, INTERNAL),
                new InvitationVerifier("http://other.test", "https://issuer.test", "organization", "fixture", true, "http://other.test"),
                new InvitationVerifier(INTERNAL + "/other", "https://issuer.test", "organization", "fixture", true, INTERNAL + "/other"))) {
            var server = MockRestServiceServer.bindTo((RestTemplate) ReflectionTestUtils.getField(verifier, "http")).build();
            var error = assertThrows(ApiException.class, () -> verifier.requireEligible(UUID.randomUUID()));
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatus());
            server.verify();
        }
    }

    @Test
    void onlySendsBearerToPinnedInternalPathAndRejectsRedirects() {
        var verifier = new InvitationVerifier(INTERNAL, "https://issuer.test", "organization", "fixture", true, INTERNAL);
        var server = MockRestServiceServer.bindTo((RestTemplate) ReflectionTestUtils.getField(verifier, "http")).build();
        for (int attempt = 0; attempt < 2; attempt++) {
            server.expect(requestTo("https://issuer.test/protocol/openid-connect/token"))
                    .andRespond(withSuccess("{\"access_token\":\"fixture-token\"}", MediaType.APPLICATION_JSON));
            server.expect(requestTo(INTERNAL + "/api/v1/internal/invitation-eligibility"))
                    .andExpect(header("Authorization", "Bearer fixture-token"))
                    .andRespond(attempt == 0 ? withSuccess("{\"eligible\":true}", MediaType.APPLICATION_JSON)
                            : withStatus(HttpStatus.TEMPORARY_REDIRECT).location(java.net.URI.create("https://other.test")));
        }
        verifier.requireEligible(UUID.randomUUID());
        var error = assertThrows(ApiException.class, () -> verifier.requireEligible(UUID.randomUUID()));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatus());
        server.verify();
    }

    @Test
    void usesServiceTokenAndMeasuresTimeoutWithoutTargetLabels() {
        var verifier = new InvitationVerifier("https://identity.test", "https://issuer.test",
                "organization", "fixture", false, "");
        var server = MockRestServiceServer.bindTo((RestTemplate) ReflectionTestUtils.getField(verifier, "http")).build();
        var registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try {
            server.expect(requestTo("https://issuer.test/protocol/openid-connect/token"))
                    .andExpect(content().string("grant_type=client_credentials&scope=invitation%3Averify"))
                    .andRespond(withSuccess("{\"access_token\":\"fixture-token\"}", MediaType.APPLICATION_JSON));
            server.expect(requestTo("https://identity.test/api/v1/internal/invitation-eligibility"))
                    .andExpect(header("Authorization", "Bearer fixture-token"))
                    .andRespond(withException(new HttpTimeoutException("timeout")));
            UUID id = UUID.randomUUID();
            var error = assertThrows(ApiException.class, () -> verifier.requireEligible(id));
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatus());
            server.verify();
            assertEquals(1, registry.get("reboot.verification.latency").tag("dependency", "invitation").timer().count());
            var counter = registry.get("reboot.category.decisions").tags("operation", "invitation",
                    "outcome", "error", "reason", "timeout").counter();
            assertEquals(1.0, counter.count());
            assertFalse(counter.getId().toString().contains(id.toString()));
        } finally {
            Metrics.removeRegistry(registry);
            registry.close();
        }
    }
}
