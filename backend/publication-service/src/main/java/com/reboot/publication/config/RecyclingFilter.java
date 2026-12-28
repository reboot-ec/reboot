package com.reboot.publication.config;

import com.reboot.publication.exception.PublicationApiException;
import io.micrometer.core.instrument.Metrics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.env.Environment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class RecyclingFilter extends OncePerRequestFilter {
    public record Workload(String subject, String scope) {}
    private final DefaultBearerTokenResolver bearer = new DefaultBearerTokenResolver();
    private final JwtDecoder decoder;
    private final String subject, client, audience;
    private final PublicationSecurityErrorHandler errors;
    public RecyclingFilter(Environment env, RestTemplateBuilder http, PublicationSecurityErrorHandler errors) {
        this.errors = errors;
        subject = env.getProperty("recycling.subject", ""); client = env.getProperty("recycling.client-id", "");
        audience = env.getProperty("recycling.audience", "");
        String issuer = env.getProperty("recycling.issuer", ""), jwks = env.getProperty("recycling.jwks-uri", "");
        if (!env.getProperty("recycling.enabled", Boolean.class, false) ||
                List.of(subject, client, audience, issuer, jwks).stream().anyMatch(String::isBlank)) { decoder = null; return; }
        var verifier = NimbusJwtDecoder.withJwkSetUri(jwks).jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(http.setConnectTimeout(Duration.ofSeconds(1)).setReadTimeout(Duration.ofSeconds(2)).build()).build();
        verifier.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer)); decoder = verifier;
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/v1/internal/publications/") ||
                (!request.getRequestURI().contains("recycling-eligibility") && !request.getRequestURI().contains("recycling-holds"));
    }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String operation = request.getRequestURI().endsWith("/closure") ? "close" :
                request.getRequestURI().endsWith("recycling-eligibility") ? "eligibility" : "hold";
        try {
            if (decoder == null) throw new JwtException("Recycling workload disabled");
            String raw = bearer.resolve(request); if (raw == null) throw new BadJwtException("Missing workload");
            Jwt jwt = decoder.decode(raw); Instant now = Instant.now();
            if (jwt.getAudience() == null || !jwt.getAudience().contains(audience) || jwt.getIssuedAt() == null
                    || jwt.getIssuedAt().isAfter(now) || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(now)
                    || jwt.getExpiresAt().isAfter(jwt.getIssuedAt().plusSeconds(300))
                    || !subject.equals(jwt.getSubject()) || !client.equals(jwt.getClaims().get("azp"))) throw new BadJwtException("Invalid workload");
            String scope = "publication:" + operation + ":recycling";
            if (!(jwt.getClaims().get("scope") instanceof String scopes) || !Arrays.asList(scopes.split(" ")).contains(scope)) throw new AccessDeniedException("Forbidden");
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new Workload(subject, scope), null,
                    List.of(new SimpleGrantedAuthority("SCOPE_" + scope)))); SecurityContextHolder.setContext(context);
            chain.doFilter(request, response);
        } catch (BadJwtException | OAuth2AuthenticationException | IllegalArgumentException e) {
            errors.commence(request, response, new BadCredentialsException("Invalid workload"));
        } catch (AccessDeniedException e) {
            errors.handle(request, response, e);
        } catch (JwtException | org.springframework.web.client.RestClientException e) {
            errors.commence(request, response, new BadCredentialsException("Workload unavailable",
                    new PublicationApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                            "DEPENDENCY_UNAVAILABLE", "Workload verification unavailable.")));
        } finally {
            SecurityContextHolder.clearContext();
            Metrics.counter("reboot.publication.recycling", "operation", operation,
                    "method", request.getMethod(), "outcome", Integer.toString(response.getStatus())).increment();
        }
    }
}
