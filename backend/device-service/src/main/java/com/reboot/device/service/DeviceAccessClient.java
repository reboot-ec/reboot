package com.reboot.device.service;

import com.reboot.device.config.DevicePrincipal;
import com.reboot.device.exception.DeviceApiException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.reboot.common.web.BearerClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
public class DeviceAccessClient {

    private final BearerClient identity;
    private final BearerClient organization;

    public DeviceAccessClient(@Value("${device.identity-url:}") String identityUrl,
                              @Value("${device.organization-url:}") String organizationUrl,
                              @Value("${device.allow-local-docker-http:false}") boolean allowLocalDockerHttp,
                              @Value("${device.identity-connect-timeout-ms:1000}") int identityConnectMillis,
                              @Value("${device.identity-read-timeout-ms:2000}") int identityReadMillis,
                              @Value("${device.organization-connect-timeout-ms:1000}") int organizationConnectMillis,
                              @Value("${device.organization-read-timeout-ms:2000}") int organizationReadMillis) {
        identity = new BearerClient(identityUrl, allowLocalDockerHttp, "http://identity-service:8081",
                identityConnectMillis, identityReadMillis);
        organization = new BearerClient(organizationUrl, allowLocalDockerHttp, "http://organization-service:8082",
                organizationConnectMillis, organizationReadMillis);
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
            com.reboot.device.CategorySignals.record("profile", "deny",
                    "CONFLICT".equals(profile.classificationStatus()) ? "conflict" : "unclassified_or_inactive");
            throw forbidden();
        }
        if (!"VERIFIED".equals(profile.classificationStatus())
                || !("INDIVIDUAL".equals(profile.accountCategory()) || "ORGANIZATIONAL".equals(profile.accountCategory()))) {
            throw unavailable();
        }
        return profile;
    }

    public void requireScope(UUID actor, UUID organizationId) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        String expected = organizationId == null ? "INDIVIDUAL" : "ORGANIZATIONAL";
        boolean allowed = auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof DevicePrincipal principal
                && principal.userId().equals(actor) && expected.equals(principal.accountCategory());
        com.reboot.device.CategorySignals.record("scope", allowed ? "allow" : "deny", expected);
        if (!allowed) throw forbidden();
    }

    public void requireMembership(UUID organizationId, UUID userId, boolean write) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof DevicePrincipal principal)
                || !userId.equals(principal.userId()) || !(authentication.getCredentials() instanceof String token)) {
            throw forbidden();
        }

        checkMembership(organizationId, userId, write, token);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Institution(UUID id, String organizationType, String status) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Directory(Institution data) {}

    public void requireRecipient(UUID organizationId, UUID actor, String token) {
        var institution = fetch(organization, "/api/v1/organizations/" + organizationId, token, Directory.class).data();
        if (institution == null || !organizationId.equals(institution.id())) throw unavailable();
        if (!"ACTIVE".equals(institution.status()) || !"INSTITUTION".equals(institution.organizationType())) {
            throw forbidden();
        }
        checkMembership(organizationId, actor, true, token);
    }

    private void checkMembership(UUID organizationId, UUID userId, boolean write, String token) {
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

    public static DeviceApiException forbidden() {
        return new DeviceApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access is forbidden.");
    }

    private <T> T fetch(BearerClient client, String path, String token, Class<T> type) {
        String dependency = client == identity ? "identity" : client == organization ? "organization" : "device";
        long start = System.nanoTime();
        try {
            return client.get(path, token, type, status -> rejection(client, status), DeviceAccessClient::unavailable);
        } catch (DeviceApiException failure) {
            if (failure.getStatus().value() == 503) com.reboot.device.CategorySignals.record("dependency", "error", dependency);
            throw failure;
        } finally {
            io.micrometer.core.instrument.Metrics.timer("reboot.verification.latency", "dependency", dependency)
                    .record(System.nanoTime() - start, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    private DeviceApiException rejection(BearerClient client, int status) {
        if (client == identity && status == 403) return forbidden();
        if (client == identity && status == 401) {
            return new DeviceApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is invalid.");
        }
        if (client == organization && (status == 403 || status == 404)) {
            return forbidden();
        }
        return unavailable();
    }

    private static DeviceApiException unavailable() {
        com.reboot.device.CategorySignals.record("verification", "error", "unavailable");
        return new DeviceApiException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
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
