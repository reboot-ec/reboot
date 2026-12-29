package com.reboot.recycling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reboot.common.web.BearerClient;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Component
class RecyclingHttp {
    record Reply(int status, JsonNode body) {}

    private final HttpClient client;
    private final ObjectMapper json;
    private final int readMillis;
    private final boolean allowDockerHttp;

    RecyclingHttp(ObjectMapper json,
                  @Value("${recycling.connect-timeout:1000ms}") Duration connectTimeout,
                  @Value("${recycling.read-timeout:2000ms}") Duration readTimeout,
                  @Value("${recycling.allow-local-docker-http:false}") boolean allowDockerHttp) {
        this.json = json;
        this.allowDockerHttp = allowDockerHttp;
        this.readMillis = Math.toIntExact(readTimeout.toMillis());
        if (connectTimeout.isZero() || connectTimeout.isNegative() || readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("HTTP dependency timeouts must be positive");
        }
        this.client = HttpClient.newBuilder().connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    URI origin(String value, String local) {
        new BearerClient(value, allowDockerHttp, local, 1000, 2000);
        return value.isBlank() ? null : URI.create(value);
    }

    Reply send(URI origin, String path, String method, String bearer, JsonNode body, boolean idempotent) {
        return send(origin, path, method, bearer, null, body, idempotent);
    }

    Reply send(URI origin, String path, String method, String bearer, String requesterBearer,
               JsonNode body, boolean idempotent) {
        if (origin == null) throw unavailable();
        URI target = origin.resolve(path);
        if (!origin.getScheme().equals(target.getScheme()) || !origin.getRawAuthority().equals(target.getRawAuthority())) {
            throw unavailable();
        }
        int retries = idempotent ? 1 : 0;
        for (int attempt = 0; ; attempt++) {
            var builder = HttpRequest.newBuilder(target).timeout(Duration.ofMillis(readMillis))
                    .header("Authorization", "Bearer " + bearer);
            if (requesterBearer != null) builder.header("X-Requester-Authorization", "Bearer " + requesterBearer);
            String requestId = MDC.get("requestId");
            if (requestId != null) builder.header("X-Request-Id", requestId);
            if (body == null) builder.method(method, HttpRequest.BodyPublishers.noBody());
            else builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body.toString()));
            try {
                var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
                int status = response.statusCode();
                if ((status >= 500 || status == 408 || status == 429) && attempt < retries) continue;
                JsonNode parsed = response.body().length == 0 ? json.getNodeFactory().missingNode()
                        : json.readTree(response.body());
                return new Reply(status, parsed);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                Signals.dependencyError("http");
                throw unavailable();
            } catch (IOException | java.util.concurrent.CompletionException failure) {
                if (attempt < retries) continue;
                Signals.dependencyError("http");
                throw unavailable();
            }
        }
    }

    static RecyclingService.Failure unavailable() {
        return new RecyclingService.Failure(RecyclingService.Error.DEPENDENCY_UNAVAILABLE);
    }

    static String text(JsonNode node, String key) {
        JsonNode value = node.path(key);
        if (!value.isTextual() || value.asText().isBlank()) throw unavailable();
        return value.asText();
    }

    static java.util.UUID uuid(JsonNode node, String key) {
        try {
            String value = text(node, key);
            java.util.UUID id = java.util.UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) throw unavailable();
            return id;
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    static long number(JsonNode node, String key) {
        JsonNode value = node.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) throw unavailable();
        return value.longValue();
    }

}
