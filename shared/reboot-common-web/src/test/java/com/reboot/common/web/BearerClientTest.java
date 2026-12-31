package com.reboot.common.web;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class BearerClientTest {
    @Test
    void onlySendsCredentialsToConfiguredOriginAndNeverFollowsRedirects() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new AtomicInteger();
        var credential = new AtomicReference<String>();
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            credential.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getResponseHeaders().set("Location", "/other");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.start();
        try {
            var client = new BearerClient("http://127.0.0.1:" + server.getAddress().getPort(), false, "", 1000, 2000);
            for (String path : List.of("https://other.example", "//other.example", "/path#fragment")) {
                assertThrows(IllegalArgumentException.class, () -> get(client, path));
            }
            assertEquals(0, calls.get());
            assertEquals("302", assertThrows(IllegalStateException.class, () -> get(client, "/me")).getMessage());
            assertEquals("Bearer sample", credential.get());
            assertEquals(1, calls.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void timeoutMapsToSanitizedFailure() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                Thread.sleep(300);
                exchange.sendResponseHeaders(401, -1);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            assertThrows(IllegalArgumentException.class, () -> new BearerClient(url, false, "", 0, 1));
            var client = new BearerClient(url, false, "", 1000, 50);
            assertEquals("unavailable", assertThrows(IllegalStateException.class, () -> get(client, "/")).getMessage());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void validationPreservesFieldAndMessageWithoutRejectedValue() {
        var errors = new BeanPropertyBindingResult(new Object(), "request");
        errors.addError(new FieldError("request", "name", "private", false, null, null, "required"));
        assertEquals(List.of("name: required"), ApiErrors.fields(errors));
    }

    private String get(BearerClient client, String path) {
        return client.get(path, "sample", String.class, status -> new IllegalStateException(String.valueOf(status)),
                () -> new IllegalStateException("unavailable"));
    }
}
