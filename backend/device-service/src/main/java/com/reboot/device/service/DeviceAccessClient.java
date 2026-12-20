package com.reboot.device.service;

import com.reboot.device.config.DevicePrincipal;
import com.reboot.device.exception.DeviceApiException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.List;
import java.util.UUID;

@Component
public class DeviceAccessClient {

    private final RestClient identity;
    private final RestClient organization;

    public DeviceAccessClient(@Value("${device.identity-url:}") String identityUrl,
                              @Value("${device.organization-url:}") String organizationUrl,
                              @Value("${device.allow-local-docker-http:false}") boolean allowLocalDockerHttp) {
        identity = client(identityUrl, allowLocalDockerHttp, "http://identity-service:8081");
        organization = client(organizationUrl, allowLocalDockerHttp, "http://organization-service:8082");
    }

    public Profile profile(String token) {
        ProfileEnvelope response = fetch(identity, "/api/v1/identity/me", token, ProfileEnvelope.class);
        Profile profile = response.data();
        if (profile == null || profile.id() == null || profile.email() == null || profile.email().isBlank()
                || profile.status() == null || profile.roles() == null
                || profile.roles().stream().anyMatch(role -> role == null || role.isBlank())) {
            throw unavailable();
        }
        if (!"ACTIVE".equals(profile.status())) {
            throw new DeviceApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is invalid.");
        }
        return profile;
    }

    public void requireMembership(UUID organizationId, UUID userId, boolean write) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof DevicePrincipal principal)
                || !userId.equals(principal.userId()) || !(authentication.getCredentials() instanceof String token)) {
            throw forbidden();
        }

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

    private <T> T fetch(RestClient client, String path, String token, Class<T> type) {
        if (client == null) {
            throw unavailable();
        }
        try {
            T body = client.get().uri(path).headers(headers -> {
                headers.setBearerAuth(token);
                String requestId = MDC.get("requestId");
                if (requestId != null) {
                    headers.set("X-Request-Id", requestId);
                }
            }).retrieve().onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                int status = response.getStatusCode().value();
                if (client == identity && (status == 401 || status == 403 || status == 404)) {
                    throw new DeviceApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is invalid.");
                }
                if (client == organization && (status == 403 || status == 404)) {
                    throw forbidden();
                }
                throw unavailable();
            }).body(type);
            if (body == null) {
                throw unavailable();
            }
            return body;
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    private static RestClient client(String value, boolean allowLocalDockerHttp, String dockerOrigin) {
        if (value.isBlank()) {
            return null;
        }
        URI origin = URI.create(value);
        boolean loopback = "localhost".equals(origin.getHost()) || "127.0.0.1".equals(origin.getHost());
        boolean localDocker = allowLocalDockerHttp && dockerOrigin.equals(value);
        if (origin.getHost() == null || origin.getUserInfo() != null || origin.getQuery() != null
                || origin.getFragment() != null || !(origin.getPath().isEmpty() || "/".equals(origin.getPath()))
                || !("https".equals(origin.getScheme()) || ((loopback || localDocker) && "http".equals(origin.getScheme())))) {
            throw new IllegalArgumentException("Service URL must use HTTPS or an authorized local HTTP origin.");
        }

        var requests = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String method) throws IOException {
                super.prepareConnection(connection, method);
                connection.setInstanceFollowRedirects(false);
            }
        };
        requests.setConnectTimeout(1000);
        requests.setReadTimeout(2000);
        return RestClient.builder().baseUrl(value).requestFactory(requests).build();
    }

    private static DeviceApiException unavailable() {
        return new DeviceApiException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                "Access could not be verified.");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Profile(UUID id, String email, String status, List<String> roles) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ProfileEnvelope(Profile data) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Membership(UUID organizationId, UUID userId, String role, String status) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MembershipEnvelope(List<Membership> data) {}
}
