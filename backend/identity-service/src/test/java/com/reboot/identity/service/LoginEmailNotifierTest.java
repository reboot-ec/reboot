package com.reboot.identity.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.ConnectException;
import java.util.concurrent.RejectedExecutionException;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.ExpectedCount;

class LoginEmailNotifierTest {

    private static final String WEBHOOK_URL = "http://localhost:5678/webhook/reboot/login-email";

    private final MockServerRestTemplateCustomizer customizer = new MockServerRestTemplateCustomizer();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CircuitBreaker circuit = CircuitBreaker.of("login-test", CircuitBreakerConfig.custom()
            .slidingWindowSize(2).minimumNumberOfCalls(2).permittedNumberOfCallsInHalfOpenState(1).build());

    @Test
    void ignoresConnectionFailure() {
        var notifier = notifier(true);
        var server = customizer.getServer();
        server.expect(requestTo(WEBHOOK_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Reboot-Webhook-Key", "test-key"))
                .andExpect(jsonPath("$.email").value("user@example.com"))
                .andExpect(jsonPath("$.fullName").value("Test User"))
                .andExpect(jsonPath("$.clientType").value("Web"))
                .andExpect(jsonPath("$.timestamp").isString())
                .andRespond(request -> {
                    throw new ConnectException("Connection refused");
                });

        assertDoesNotThrow(() -> notifyLogin(notifier));
        server.verify();
    }

    @Test
    void ignoresWebhookServerError() {
        var notifier = notifier(true);
        var server = customizer.getServer();
        server.expect(requestTo(WEBHOOK_URL)).andRespond(withServerError());

        assertDoesNotThrow(() -> notifyLogin(notifier));
        server.verify();
    }

    @Test
    void skipsRequestWhenDisabled() {
        var notifier = notifier(false);

        notifyLogin(notifier);
        customizer.getServer().verify();
    }

    @Test
    void skipsCallsWhileOpenAndRecoversAfterAHealthyProbe() {
        var notifier = notifier(true);
        var server = customizer.getServer();
        server.expect(ExpectedCount.times(2), requestTo(WEBHOOK_URL)).andRespond(withServerError());
        server.expect(requestTo(WEBHOOK_URL)).andRespond(withSuccess());

        notifyLogin(notifier);
        notifyLogin(notifier);
        assertEquals(CircuitBreaker.State.OPEN, circuit.getState());
        notifyLogin(notifier);
        circuit.transitionToHalfOpenState();
        notifyLogin(notifier);
        assertEquals(CircuitBreaker.State.CLOSED, circuit.getState());
        server.verify();
    }

    @Test
    void sendsOnlyOnceForAKeycloakSession() {
        var notifier = notifier(true);
        var server = customizer.getServer();
        server.expect(requestTo(WEBHOOK_URL)).andRespond(withSuccess());
        when(jdbc.update(anyString(), eq("https://issuer.example"), eq("session"))).thenReturn(1, 0);

        notifier.notifyOidcSession("https://issuer.example", "session", "user@example.com", "Test User");
        notifier.notifyOidcSession("https://issuer.example", "session", "user@example.com", "Test User");
        server.verify();
    }

    @Test
    void queueRejectionDoesNotInterruptAuthentication() {
        var notifier = new LoginEmailNotifier(new RestTemplateBuilder(customizer),
                task -> { throw new RejectedExecutionException(); }, circuit, jdbc, true, WEBHOOK_URL, "test-key");
        assertDoesNotThrow(() -> notifyLogin(notifier));
        assertDoesNotThrow(() -> notifier.notifyOidcSession(
                "https://issuer.example", "session", "user@example.com", "Test User"));
        customizer.getServer().verify();
    }

    private LoginEmailNotifier notifier(boolean enabled) {
        return new LoginEmailNotifier(new RestTemplateBuilder(customizer), Runnable::run,
                circuit, jdbc, enabled, WEBHOOK_URL, "test-key");
    }

    private void notifyLogin(LoginEmailNotifier notifier) {
        notifier.notifyLogin("user@example.com", "Test User", "Web");
    }
}
