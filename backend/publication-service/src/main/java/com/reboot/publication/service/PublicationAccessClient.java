package com.reboot.publication.service;

import com.reboot.publication.config.PublicationPrincipal;
import com.reboot.publication.exception.PublicationApiException;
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
public class PublicationAccessClient {

    private final RestClient identity;
    private final RestClient device;
    private final RestClient organization;

    public PublicationAccessClient(@Value("${publication.identity-url:}") String identityUrl,
                              @Value("${publication.organization-url:}") String organizationUrl,
                              @Value("${publication.device-url:}") String deviceUrl,
                              @Value("${publication.allow-local-docker-http:false}") boolean allowLocalDockerHttp) {
        identity = client(identityUrl, allowLocalDockerHttp, "http://identity-service:8081");
        organization = client(organizationUrl, allowLocalDockerHttp, "http://organization-service:8082");
        device = client(deviceUrl, allowLocalDockerHttp, "http://device-service:8083");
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
            throw new PublicationApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is invalid.");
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
                if (status == 401 || (client == identity && (status == 403 || status == 404))) {
                    throw new PublicationApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is invalid.");
                }
                if (client == device && status == 404) {
                    throw new PublicationApiException(HttpStatus.NOT_FOUND, "DEVICE_NOT_FOUND", "Device not found.");
                }
                if (status == 403 || (client == organization && status == 404)) {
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

    private static PublicationApiException unavailable() {
        return new PublicationApiException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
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
