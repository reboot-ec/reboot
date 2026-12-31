package com.reboot.donation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reboot.common.web.ApiErrors;
import com.reboot.common.web.BearerClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

@Component
class Dependencies {
    private final HttpClient http;
    private final ObjectMapper json;
    private final Signals signals;
    private final int connect;
    private final int read;
    private final int backoff;
    private final boolean docker;
    static final ThreadLocal<Long> DEADLINE = new ThreadLocal<>();

    Dependencies(ObjectMapper json, Signals signals, @Value("${donation.connect-ms:1000}") int connect,
                 @Value("${donation.read-ms:2000}") int read, @Value("${donation.retry-ms:100}") int backoff,
                 @Value("${donation.allow-local-docker-http:false}") boolean docker) {
        this.json = json;
        this.signals = signals;
        this.connect = connect;
        this.read = read;
        this.backoff = backoff;
        this.docker = docker;
        http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(connect))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    URI origin(String value, String local) {
        // Apply the common client's HTTPS and exact local-origin policy before any credential is attached.
        new BearerClient(value, docker, local, connect, read);
        return value.isBlank() ? null : URI.create(value);
    }

    static DonationService.Failure unavailable() {
        return new DonationService.Failure(DonationService.Error.DEPENDENCY_UNAVAILABLE);
    }

    static String field(JsonNode node, String key) {
        if (node == null || !node.path(key).isTextual() || node.path(key).asText().isBlank()) throw unavailable();
        return node.path(key).asText();
    }

    static UUID id(JsonNode node, String key) {
        String value = field(node, key);
        try {
            UUID id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) throw unavailable();
            return id;
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    static long remaining(long max) {
        Long deadline = DEADLINE.get();
        long left = deadline == null ? max : Math.min(max, (deadline-System.nanoTime())/1_000_000);
        if (left <= 0) throw unavailable();
        return left;
    }

    private static final class TransientFailure extends DonationService.Failure {
        TransientFailure(Throwable cause) {
            super(DonationService.Error.DEPENDENCY_UNAVAILABLE);
            initCause(cause);
        }
    }

    <T> T get(Supplier<T> call) {
        try {
            return call.get();
        } catch (TransientFailure failure) {
            if (backoff > 0) {
                try {
                    Thread.sleep(remaining(backoff));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw unavailable();
                }
            }
            return call.get();
        }
    }

    record Reply(int status, JsonNode body) {}

    Reply send(String dependency, String op, HttpRequest.Builder builder) {
        return signals.timed(dependency, op, () -> {
            HttpRequest request = builder.timeout(Duration.ofMillis(remaining(read)))
                    .setHeader("X-Request-Id", ApiErrors.requestId()).build();
            var future = http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
            try {
                var response = future.get(remaining(read), java.util.concurrent.TimeUnit.MILLISECONDS);
                int status = response.statusCode();
                if (status >= 500 || status == 429 || status == 408) {
                    throw new TransientFailure(status == 408 || status == 504
                            ? new java.net.http.HttpTimeoutException("Dependency timeout") : null);
                }
                if (status >= 300 && status < 400) throw unavailable();
                JsonNode body = response.body().length == 0 ? json.getNodeFactory().missingNode() : json.readTree(response.body());
                if (status >= 400) signals.event(dependency, "rejected");
                return new Reply(status, body);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw unavailable();
            } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException failure) {
                throw new TransientFailure(failure);
            } catch (IOException invalidBody) {
                throw unavailable();
            } finally {
                future.cancel(true);
            }
        });
    }
}
