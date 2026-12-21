package com.reboot.publication.service;

import com.reboot.publication.config.PublicationPrincipal;
import com.reboot.publication.exception.PublicationApiException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.reboot.common.web.BearerClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
public class PublicationAccessClient {

    private final BearerClient identity;
    private final BearerClient device;
    private final BearerClient organization;

    public PublicationAccessClient(@Value("${publication.identity-url:}") String identityUrl,
                              @Value("${publication.organization-url:}") String organizationUrl,
                              @Value("${publication.device-url:}") String deviceUrl,
                              @Value("${publication.allow-local-docker-http:false}") boolean allowLocalDockerHttp,
                              @Value("${publication.identity-connect-timeout-ms:1000}") int identityConnectMillis,
                              @Value("${publication.identity-read-timeout-ms:2000}") int identityReadMillis,
                              @Value("${publication.organization-connect-timeout-ms:1000}") int organizationConnectMillis,
                              @Value("${publication.organization-read-timeout-ms:2000}") int organizationReadMillis,
                              @Value("${publication.device-connect-timeout-ms:1000}") int deviceConnectMillis,
                              @Value("${publication.device-read-timeout-ms:2000}") int deviceReadMillis) {
        identity = new BearerClient(identityUrl, allowLocalDockerHttp, "http://identity-service:8081",
                identityConnectMillis, identityReadMillis);
        organization = new BearerClient(organizationUrl, allowLocalDockerHttp, "http://organization-service:8082",
                organizationConnectMillis, organizationReadMillis);
        device = new BearerClient(deviceUrl, allowLocalDockerHttp, "http://device-service:8083",
                deviceConnectMillis, deviceReadMillis);
    }

    public Profile profile(String token) {
        ProfileEnvelope response = fetch(identity, "/api/v1/identity/me", token, ProfileEnvelope.class);
        Profile profile = response.data();
        if (profile == null || profile.id() == null || profile.email() == null || profile.email().isBlank()
                || profile.status() == null || profile.roles() == null
                || profile.roles().stream().anyMatch(role -> role == null || role.isBlank())) {
            throw unavailable();
        }
        if (!"ACTIVE".equals(profile.status()) || "PENDING".equals(profile.classificationStatus())
                || "CONFLICT".equals(profile.classificationStatus())) {
            com.reboot.publication.CategorySignals.record("profile", "deny",
                    "CONFLICT".equals(profile.classificationStatus()) ? "conflict" : "unclassified_or_inactive");
            throw forbidden();
        }
        if (!"VERIFIED".equals(profile.classificationStatus())
                || !("INDIVIDUAL".equals(profile.accountCategory()) || "ORGANIZATIONAL".equals(profile.accountCategory()))) {
            throw unavailable();
        }
        return profile;
    }

    private String token(UUID userId) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof PublicationPrincipal principal)
                || !userId.equals(principal.userId())
                || !(authentication.getCredentials() instanceof org.springframework.security.oauth2.jwt.Jwt jwt)) {
            throw forbidden();
        }
        return jwt.getTokenValue();
    }

    public DeviceState verifyDevice(UUID id, UUID organizationId, UUID userId) {
        String query = organizationId == null ? "" : "?organizationId=" + organizationId;
        var state = fetch(device, "/api/v1/devices/" + id + "/publication-access" + query,
                token(userId), DeviceEnvelope.class).data();
        if (state == null || !id.equals(state.id()) || state.version() == null || state.version() < 0
                || state.status() == null || state.condition() == null
                || !List.of("WORKING", "DAMAGED", "PARTIALLY_WORKING", "UNKNOWN").contains(state.condition())) {
            throw unavailable();
        }
        if (!"ACTIVE".equals(state.status())) {
            throw new PublicationApiException(HttpStatus.CONFLICT, "DEVICE_INELIGIBLE", "Device is not active.");
        }
        return state;
    }

    public record DeviceState(UUID id, String status, String condition, Long version) {}
    private record DeviceEnvelope(DeviceState data) {}

    public void requireScope(UUID actor, UUID organizationId) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        String expected = organizationId == null ? "INDIVIDUAL" : "ORGANIZATIONAL";
        boolean allowed = auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof PublicationPrincipal principal
                && principal.userId().equals(actor) && expected.equals(principal.accountCategory());
        com.reboot.publication.CategorySignals.record("scope", allowed ? "allow" : "deny", expected);
        if (!allowed) throw forbidden();
    }

    public void requireMembership(UUID organizationId, UUID userId, boolean write) {
        String token = token(userId);
        var response = fetch(organization, "/api/v1/organizations/" + organizationId + "/members",
                token, MembershipEnvelope.class);
        if (response.data() == null) {
            throw unavailable();
        }
        boolean authorized = response.data().stream().anyMatch(member -> member != null
                && organizationId.equals(member.organizationId()) && userId.equals(member.userId())
                && "ACTIVE".equals(member.status())
                && ("OWNER".equals(member.role()) || "ADMIN".equals(member.role())
                    || (!write && "MEMBER".equals(member.role()))));
        if (!authorized) {
            throw forbidden();
        }
    }

    public static PublicationApiException forbidden() {
        return new PublicationApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access is forbidden.");
    }

    private <T> T fetch(BearerClient client, String path, String token, Class<T> type) {
        String dependency = client == identity ? "identity" : client == organization ? "organization" : "device";
        long start = System.nanoTime();
        try {
            return client.get(path, token, type, status -> rejection(client, status), PublicationAccessClient::unavailable);
        } catch (PublicationApiException failure) {
            if (failure.getStatus().value() == 503) com.reboot.publication.CategorySignals.record("dependency", "error", dependency);
            throw failure;
        } finally {
            io.micrometer.core.instrument.Metrics.timer("reboot.verification.latency", "dependency", dependency)
                    .record(System.nanoTime() - start, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    private PublicationApiException rejection(BearerClient client, int status) {
        if (status == 401) {
            return new PublicationApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is invalid.");
        }
        if (client == device && status == 404) {
            return new PublicationApiException(HttpStatus.NOT_FOUND, "DEVICE_NOT_FOUND", "Device not found.");
        }
        if (status == 403 || (client == organization && status == 404)) {
            return forbidden();
        }
        return unavailable();
    }

    private static PublicationApiException unavailable() {
        com.reboot.publication.CategorySignals.record("verification", "error", "unavailable");
        return new PublicationApiException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                "Access could not be verified.");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Profile(UUID id, String email, String status, List<String> roles,
                          String classificationStatus, String accountCategory) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ProfileEnvelope(Profile data) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Membership(UUID organizationId, UUID userId, String role, String status) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MembershipEnvelope(List<Membership> data) {}
}
