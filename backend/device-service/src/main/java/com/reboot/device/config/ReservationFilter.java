package com.reboot.device.config;

import com.reboot.common.web.ApiErrors;
import com.reboot.device.exception.DeviceApiException;
import com.reboot.device.service.DeviceAccessClient;
import io.micrometer.core.instrument.Metrics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.env.Environment;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class ReservationFilter extends OncePerRequestFilter {
    public record Workload(String subject, UUID requester, String scope) {}

    private static final Logger log = LoggerFactory.getLogger(ReservationFilter.class);
    private final DefaultBearerTokenResolver bearer = new DefaultBearerTokenResolver();
    private final DefaultBearerTokenResolver requester = new DefaultBearerTokenResolver();
    private final JwtDecoder workload;
    private final JwtDecoder users;
    private final boolean oidc;
    private final DeviceAccessClient access;
    private final DeviceSecurityErrorHandler errors;
    private final String subject;
    private final String client;
    private final String audience;
    private final String donation;
    private final String publication;
    private final String recycling;
    private final String publicationReader;

    ReservationFilter(Environment env, RestTemplateBuilder http, JwtDecoder users, boolean oidc,
                      DeviceAccessClient access, DeviceSecurityErrorHandler errors) {
        this.users = users;
        this.oidc = oidc;
        this.access = access;
        this.errors = errors;
        requester.setBearerTokenHeaderName("X-Requester-Authorization");
        subject = env.getProperty("reservation.subject", "");
        client = env.getProperty("reservation.client-id", "");
        donation = env.getProperty("donation.enabled", Boolean.class, false)
                ? env.getProperty("reservation.donation.subject", "") : "";
        publication = donation.isBlank() ? "" : env.getProperty("reservation.publication.subject", "");
        recycling = env.getProperty("reservation.recycling.subject", "");
        publicationReader = env.getProperty("reservation.publication.subject", "");
        audience = env.getProperty("reservation.audience", "");
        String issuer = env.getProperty("reservation.issuer", "");
        String jwks = env.getProperty("reservation.jwks-uri", "");
        if (List.of(subject, client, audience, issuer, jwks).stream().anyMatch(String::isBlank)) {
            workload = null;
            return;
        }
        for (String endpoint : List.of(issuer, jwks)) {
            URI uri = URI.create(endpoint);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
                throw new IllegalArgumentException("Reservation issuer and JWKS require HTTPS.");
            }
        }
        var decoder = NimbusJwtDecoder.withJwkSetUri(jwks)
                .jwsAlgorithm(org.springframework.security.oauth2.jose.jws.SignatureAlgorithm.RS256)
                .restOperations(http.setConnectTimeout(Duration.ofSeconds(2))
                        .setReadTimeout(Duration.ofSeconds(3)).build()).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        workload = decoder;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().substring(request.getContextPath().length())
                .startsWith("/api/v1/internal/devices/");
    }

    private Workload authenticate(HttpServletRequest request) {
        String token = bearer.resolve(request);
        if (token == null) throw new BadJwtException("Missing workload");
        if (workload == null) throw new JwtException("Workload verification disabled");
        Jwt jwt = workload.decode(token);
        Instant now = Instant.now();
        if (jwt.getAudience() == null || !jwt.getAudience().contains(audience)
                || jwt.getIssuedAt() == null || jwt.getIssuedAt().isAfter(now)
                || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(now)
                || jwt.getExpiresAt().isAfter(jwt.getIssuedAt().plusSeconds(300))
                || (jwt.getNotBefore() != null && jwt.getNotBefore().isAfter(now))) {
            throw new BadJwtException("Invalid workload claims");
        }
        String scope = operation(request);
        String expectedSubject = subject;
        String expectedClient = client;
        if (scope.endsWith(":recycling")) {
            if (recycling.isBlank() || recycling.equals(subject) || recycling.equals(donation)) {
                throw DeviceAccessClient.forbidden();
            }
            expectedSubject = recycling;
            expectedClient = "reboot-recycling-service";
            boolean readOnly = scope.equals("device:eligibility:recycling")
                    || (scope.equals("device:reserve:recycling") && "GET".equals(request.getMethod()));
            if (readOnly && !publicationReader.isBlank() && !publicationReader.equals(subject)
                    && !publicationReader.equals(donation) && !publicationReader.equals(recycling)
                    && publicationReader.equals(jwt.getSubject())) {
                expectedSubject = publicationReader;
                expectedClient = "reboot-publication-service";
            }
        } else if (!scope.equals("device:reserve:repair")) {
            if (donation.isBlank() || donation.equals(subject) || client.equals("reboot-donation-service")) {
                throw DeviceAccessClient.forbidden();
            }
            expectedSubject = donation;
            expectedClient = "reboot-donation-service";
            if (scope.equals("device:eligibility:donation") && !publication.isBlank()
                    && !publication.equals(subject) && !publication.equals(donation)
                    && publication.equals(jwt.getSubject())) {
                expectedSubject = publication;
                expectedClient = "reboot-publication-service";
            }
        }
        if (!expectedSubject.equals(jwt.getSubject()) || !expectedClient.equals(jwt.getClaims().get("azp"))
                || !(jwt.getClaims().get("scope") instanceof String scopes)
                || !Arrays.asList(scopes.split(" ")).contains(scope)) {
            throw DeviceAccessClient.forbidden();
        }
        // Recycling acquisition relies on the stored consent, never on an owner token.
        if (!"PUT".equals(request.getMethod()) || scope.equals("device:reserve:recycling")) {
            return new Workload(expectedSubject, null, scope);
        }
        boolean transfer = scope.equals("device:transfer:donation");
        String raw = requester.resolve(request);
        if (raw == null && transfer) return new Workload(expectedSubject, null, scope);
        if (raw == null) throw new BadJwtException("Missing requester");
        var user = users.decode(raw);
        if (user.getSubject() == null || user.getSubject().isBlank()) throw new BadJwtException("Missing subject");
        var profile = access.profile(raw);
        if ((!oidc && !profile.id().equals(UUID.fromString(user.getSubject())))
                || !(transfer ? "ORGANIZATIONAL" : "INDIVIDUAL").equals(profile.accountCategory())) {
            throw DeviceAccessClient.forbidden();
        }
        return new Workload(expectedSubject, profile.id(), scope);
    }

    private String operation(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path.endsWith("/eligibility/recycling")) return "device:eligibility:recycling";
        if (path.contains("/recycling-consents/")) return "device:consent:recycling";
        if (path.endsWith("/donation-eligibility")) return "device:eligibility:donation";
        if (path.contains("/transfers/")) return "device:transfer:donation";
        String purpose = request.getParameter("purpose");
        if ("RECYCLING".equals(purpose)) return "device:reserve:recycling";
        return "DONATION".equals(purpose) ? "device:reserve:donation" : "device:reserve:repair";
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        long start = System.nanoTime();
        String method = switch (request.getMethod()) {
            case "PUT", "GET", "DELETE" -> request.getMethod();
            default -> "OTHER";
        };
        String purpose = "REPAIR".equals(request.getParameter("purpose")) ? "REPAIR"
                : "DONATION".equals(request.getParameter("purpose")) ? "DONATION"
                : operation(request).endsWith(":recycling") ? "RECYCLING" : "OTHER";
        String action = switch (operation(request)) {
            case "device:transfer:donation" -> "transfers";
            case "device:eligibility:donation", "device:eligibility:recycling" -> "eligibility";
            case "device:consent:recycling" -> "consents";
            default -> "reservations";
        };
        boolean completed = false;
        try {
            Workload principal;
            try {
                principal = authenticate(request);
            } catch (DeviceApiException ex) {
                switch (ex.getStatus().value()) {
                    case 403 -> errors.handle(request, response, new AccessDeniedException("Forbidden"));
                    case 401 -> errors.commence(request, response, new BadCredentialsException("Invalid requester"));
                    default -> errors.dependencyUnavailable(response);
                }
                return;
            } catch (BadJwtException | OAuth2AuthenticationException | IllegalArgumentException ex) {
                errors.commence(request, response, new BadCredentialsException("Invalid token"));
                return;
            } catch (JwtException | org.springframework.web.client.RestClientException ex) {
                errors.dependencyUnavailable(response);
                return;
            }
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal,
                    "transfers".equals(action) ? requester.resolve(request) : null,
                    List.of(new SimpleGrantedAuthority("SCOPE_" + principal.scope()))));
            SecurityContextHolder.setContext(context);
            chain.doFilter(request, response);
            completed = true;
        } finally {
            SecurityContextHolder.clearContext();
            String result = !completed && response.getStatus() < 400 ? "500" : Integer.toString(response.getStatus());
            if (response.getStatus() == 401 || response.getStatus() == 403) {
                Metrics.counter("reboot.device.authorization.failures", "action", action).increment();
            }
            Metrics.counter("reboot.device." + action, "method", method, "purpose", purpose,
                    "outcome", result).increment();
            Metrics.timer("reboot.device.reservation.latency", "method", method,
                    "route", switch (action) {
                        case "eligibility" -> "RECYCLING".equals(purpose)
                                ? "/api/v1/internal/devices/{deviceId}/eligibility/recycling"
                                : "/api/v1/internal/devices/{deviceId}/donation-eligibility";
                        case "consents" -> "/api/v1/internal/devices/{deviceId}/recycling-consents/{consentId}";
                        case "transfers" -> "/api/v1/internal/devices/{deviceId}/reservations/{reservationId}/transfers/{transferId}";
                        default -> "/api/v1/internal/devices/{deviceId}/reservations/{reservationId}";
                    })
                    .record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
            String correlation = ApiErrors.requestId();
            log.info("action={} method={} purpose={} result={} requestId={}",
                    action, method, purpose, result, correlation.matches("[a-zA-Z0-9._-]{1,128}") ? correlation : "invalid");
        }
    }
}
