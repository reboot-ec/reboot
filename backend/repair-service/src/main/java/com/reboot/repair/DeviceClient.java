package com.reboot.repair;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static com.reboot.repair.Dependencies.*;
import static com.reboot.repair.RepairCreation.*;

@Component
class DeviceClient {
    private final Dependencies calls;
    private final URI device;
    private final URI issuer;
    private final String client;
    private final String secret;
    private final String subject;

    DeviceClient(Dependencies calls, @Value("${repair.device-base-url:}") String device,
                 @Value("${reservation.token-url:}") String tokenUrl,
                 @Value("${reservation.client-id:}") String client,
                 @Value("${reservation.client-secret:}") String secret,
                 @Value("${reservation.subject:}") String subject) {
        this.calls = calls;
        this.device = calls.origin(device, "http://device-service:8083");
        this.client = client;
        this.secret = secret;
        this.subject = subject;
        issuer = tokenUrl.isBlank() ? null : URI.create(tokenUrl);
        if (issuer != null && (!"https".equals(issuer.getScheme()) || issuer.getHost() == null
                || issuer.getUserInfo() != null || issuer.getFragment() != null || issuer.getQuery() != null)) {
            throw new IllegalArgumentException("Workload token endpoint requires HTTPS");
        }
    }

    private String workload() {
        if (issuer == null || client.isBlank() || secret.isBlank() || subject.isBlank()) throw unavailable();
        String form = "grant_type=client_credentials&scope=device%3Areserve%3Arepair&client_id="
                + URLEncoder.encode(client, StandardCharsets.UTF_8) + "&client_secret="
                + URLEncoder.encode(secret, StandardCharsets.UTF_8);
        var reply = calls.send("issuer", "token", HttpRequest.newBuilder(issuer)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)));
        if (reply.status() != 200 || !"Bearer".equalsIgnoreCase(field(reply.body(), "token_type"))) throw unavailable();
        return field(reply.body(), "access_token");
    }

    Reservation acquire(Binding binding, String requester) {
        return exchange("PUT", binding, requester);
    }

    Reservation lookup(Binding binding) {
        return calls.get(() -> exchange("GET", binding, null));
    }

    Reservation release(Binding binding) {
        return exchange("DELETE", binding, null);
    }

    private Reservation exchange(String method, Binding b, String requester) {
        if (device == null || subject.isBlank()) throw unavailable();
        if (!subject.equals(b.serviceSubject()) || !"REPAIR".equals(b.purpose())) {
            throw new RepairException("RESERVATION_INCONSISTENT");
        }
        URI target = device.resolve("/api/v1/internal/devices/" + b.deviceId() + "/reservations/"
                + b.reservationId() + "?purpose=REPAIR&operationId=" + b.operationId() + "&requesterId=" + b.requesterId());
        for (int attempt = 0; attempt < 2; attempt++) {
            var request = HttpRequest.newBuilder(target).method(method, HttpRequest.BodyPublishers.noBody())
                    .header("Authorization", "Bearer " + workload());
            if ("PUT".equals(method)) request.header("X-Requester-Authorization", "Bearer " + requester);
            var response = calls.send("device", method, request);
            int status = response.status();
            if (status == 401 && attempt == 0) continue;
            if (status == 401) throw new RepairException("WORKLOAD_DENIED");
            if (status == 404) throw new RepairException("NOT_FOUND");
            if (status == 403) {
                if ("PUT".equals(method)) throw new RepairException("FORBIDDEN");
                throw new RepairException("WORKLOAD_DENIED");
            }
            if (status == 422) throw new RepairException("VALIDATION_FAILED");
            if (status == 409) {
                String code = response.body().path("error").path("code").asText();
                if (Set.of("DEVICE_RESERVED","RESERVATION_CLOSED","DEVICE_ARCHIVED").contains(code)) {
                    throw new RepairException(code);
                }
                throw new RepairException("RESERVATION_INCONSISTENT");
            }
            if (status != 200 && !(status == 201 && "PUT".equals(method))) throw unavailable();
            var data = response.body().path("data");
            var actual = new Binding(id(data,"reservationId"), id(data,"deviceId"), field(data,"purpose"),
                    id(data,"operationId"), id(data,"requesterId"), field(data,"serviceSubject"));
            if (!actual.equals(b)) throw new RepairException("RESERVATION_INCONSISTENT");
            String state = field(data, "state");
            if (!Set.of("ACTIVE","RELEASED","CANCELLED").contains(state)) throw unavailable();
            return new Reservation(actual, state);
        }
        throw unavailable();
    }
}
