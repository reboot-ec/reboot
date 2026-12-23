package com.reboot.publication.config;

import com.reboot.common.web.ApiErrors;
import com.reboot.publication.exception.PublicationApiException;
import io.micrometer.core.instrument.Metrics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

final class DonationFilter extends OncePerRequestFilter {
    private final DefaultBearerTokenResolver bearer = new DefaultBearerTokenResolver();
    private final PublicationSecurityErrorHandler errors;
    private final String subject;
    private final String audience;
    private final JwtDecoder decoder;

    DonationFilter(Environment env, RestTemplateBuilder http, PublicationSecurityErrorHandler errors) {
        this.errors = errors;
        subject = env.getProperty("donation.subject", "");
        audience = env.getProperty("donation.audience", "");
        String issuer = env.getProperty("donation.issuer", "");
        String jwks = env.getProperty("donation.jwks-uri", "");
        if (!env.getProperty("donation.enabled", Boolean.class, false)
                || List.of(subject, audience, issuer, jwks).stream().anyMatch(String::isBlank)) {
            decoder = null;
            return;
        }
        for (String endpoint : List.of(issuer, jwks)) {
            URI uri = URI.create(endpoint);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
                throw new IllegalArgumentException("HTTPS workload issuer and keys required");
            }
        }
        var verifier = NimbusJwtDecoder.withJwkSetUri(jwks).jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(http.setConnectTimeout(Duration.ofSeconds(1))
                        .setReadTimeout(Duration.ofSeconds(2)).build()).build();
        verifier.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        decoder = verifier;
    }

    private void authenticate(HttpServletRequest request, String operation) {
        String raw = bearer.resolve(request);
        if (raw == null) throw new BadJwtException("Missing workload");
        if (decoder == null) throw new JwtException("Disabled");
        var jwt = decoder.decode(raw);
        Instant now = Instant.now();
        if (jwt.getAudience() == null || !jwt.getAudience().contains(audience)
                || jwt.getIssuedAt() == null || jwt.getIssuedAt().isAfter(now)
                || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(now)
                || jwt.getExpiresAt().isAfter(jwt.getIssuedAt().plusSeconds(300))
                || (jwt.getNotBefore() != null && jwt.getNotBefore().isAfter(now))) {
            throw new BadJwtException("Invalid workload");
        }
        String scope = "publication:" + operation + ":donation";
        if (!subject.equals(jwt.getSubject()) || !"reboot-donation-service".equals(jwt.getClaims().get("azp"))
                || !(jwt.getClaims().get("scope") instanceof String scopes)
                || !Arrays.asList(scopes.split(" ")).contains(scope)) {
            throw new AccessDeniedException("Forbidden");
        }
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(subject, null,
                List.of(new SimpleGrantedAuthority("SCOPE_" + scope))));
        SecurityContextHolder.setContext(context);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        String operation = path.endsWith("/closure") ? "close"
                : path.endsWith("/donation-eligibility") ? "eligibility" : "hold";
        String method = switch (request.getMethod()) {
            case "GET", "PUT", "DELETE" -> request.getMethod();
            default -> "OTHER";
        };
        boolean completed = false;
        try {
            try {
                authenticate(request, operation);
            } catch (BadJwtException | OAuth2AuthenticationException | IllegalArgumentException e) {
                errors.commence(request, response, new BadCredentialsException("Invalid workload"));
                return;
            } catch (AccessDeniedException e) {
                errors.handle(request, response, e);
                return;
            } catch (JwtException | org.springframework.web.client.RestClientException e) {
                errors.commence(request, response, new BadCredentialsException("Workload unavailable",
                        new PublicationApiException(HttpStatus.SERVICE_UNAVAILABLE,
                                "DEPENDENCY_UNAVAILABLE", "Workload verification unavailable.")));
                return;
            }
            chain.doFilter(request, response);
            completed = true;
        } finally {
            SecurityContextHolder.clearContext();
            String status = !completed && response.getStatus() < 400 ? "500" : Integer.toString(response.getStatus());
            Metrics.counter("reboot.publication.donation", "operation", operation, "method", method,
                    "outcome", status).increment();
            String correlation = ApiErrors.requestId();
            LoggerFactory.getLogger(DonationFilter.class).info(
                    "action={} method={} result={} requestId={}", operation, method, status,
                    correlation.matches("[a-zA-Z0-9._-]{1,128}") ? correlation : "invalid");
        }
    }
}
