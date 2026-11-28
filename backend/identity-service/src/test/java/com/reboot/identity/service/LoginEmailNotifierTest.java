package com.reboot.identity.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;

import java.net.ConnectException;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;

class LoginEmailNotifierTest {

    private static final String WEBHOOK_URL = "http://localhost:5678/webhook/reboot/login-email";

    private final MockServerRestTemplateCustomizer customizer = new MockServerRestTemplateCustomizer();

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

    private LoginEmailNotifier notifier(boolean enabled) {
        return new LoginEmailNotifier(new RestTemplateBuilder(customizer), enabled, WEBHOOK_URL, "test-key");
    }

    private void notifyLogin(LoginEmailNotifier notifier) {
        notifier.notifyLogin("user@example.com", "Test User", "Web");
    }
}
