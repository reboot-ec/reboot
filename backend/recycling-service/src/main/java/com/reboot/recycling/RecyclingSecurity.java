package com.reboot.recycling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reboot.common.security.AccessTokenDecoder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@Configuration
class RecyclingSecurity {
    @Bean
    JwtDecoder jwtDecoder(@Value("${JWT_SECRET:}") String secret,
                          @Value("${recycling.oidc-enabled:false}") boolean oidc,
                          @Value("${recycling.oidc-issuer:}") String issuer,
                          @Value("${recycling.oidc-audience:}") String audience,
                          @Value("${recycling.oidc-public-key:}") String key) {
        var decoder = AccessTokenDecoder.create(secret, oidc, issuer, audience, key, "JWT_SECRET");
        return token -> {
            try {
                var jwt = decoder.decode(token);
                if (jwt.getSubject() == null || jwt.getSubject().isBlank()) throw new IllegalArgumentException();
                if (!oidc) uuid(jwt.getSubject());
                return jwt;
            } catch (org.springframework.security.oauth2.jwt.JwtException | IllegalArgumentException invalid) {
                throw new org.springframework.security.oauth2.jwt.BadJwtException("Invalid credentials");
            }
        };
    }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, ObjectMapper mapper,
                              @Value("${cors.allowed-origins:}") List<String> origins) throws Exception {
        var cors = new CorsConfiguration();
        if (origins.contains("*")) throw new IllegalArgumentException("Explicit CORS origins required");
        cors.setAllowedOrigins(origins);
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Request-Id", "Idempotency-Key"));
        cors.setExposedHeaders(List.of("X-Request-Id", "Location"));
        cors.setAllowedMethods(List.of("GET", "POST"));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/recycling/**", cors);
        org.springframework.security.web.AuthenticationEntryPoint unauthorized =
                (request, response, failure) -> fail(response, mapper, RecyclingService.Error.UNAUTHORIZED);
        return http.csrf(csrf -> csrf.disable()).cors(config -> config.configurationSource(source))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/v3/api-docs/**",
                                "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/actuator/prometheus").hasAuthority("SCOPE_recycling:metrics")
                        .requestMatchers("/api/v1/recycling", "/api/v1/recycling/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(resource -> resource.jwt(jwt -> {})
                        .authenticationEntryPoint(unauthorized))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler((request, response, failure) ->
                                fail(response, mapper, RecyclingService.Error.FORBIDDEN)))
                .build();
    }

    void authorize(RecyclingService.Actor actor, RecyclingService.Profile profile,
                   RecyclingService.Membership membership, boolean write) {
        if (actor == null || actor.userId() == null || profile == null
                || !"ACTIVE".equals(profile.status()) || !"VERIFIED".equals(profile.classificationStatus())) {
            throw new RecyclingService.Failure(RecyclingService.Error.FORBIDDEN);
        }
        if (actor.organizationId() == null) {
            if (!"INDIVIDUAL".equals(profile.accountCategory())) {
                throw new RecyclingService.Failure(RecyclingService.Error.FORBIDDEN);
            }
            return;
        }
        if (!"ORGANIZATIONAL".equals(profile.accountCategory()) || membership == null
                || !"RECYCLING_CENTER".equals(membership.organizationType())
                || !"ACTIVE".equals(membership.organizationStatus())
                || !"ACTIVE".equals(membership.membershipStatus())) {
            throw new RecyclingService.Failure(RecyclingService.Error.FORBIDDEN);
        }
        boolean writer = "OWNER".equals(membership.role()) || "ADMIN".equals(membership.role());
        if (!writer && (write || !"MEMBER".equals(membership.role()))) {
            throw new RecyclingService.Failure(RecyclingService.Error.FORBIDDEN);
        }
    }

    static UUID uuid(String value) {
        UUID id = UUID.fromString(value);
        if (!id.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException("Expected UUID");
        return id;
    }

    private void fail(jakarta.servlet.http.HttpServletResponse response, ObjectMapper mapper,
                      RecyclingService.Error code) throws IOException {
        var failure = new RecyclingService.Failure(code);
        if (failure.status() == 401) response.setHeader("WWW-Authenticate", "Bearer");
        response.setStatus(failure.status());
        response.setContentType("application/json");
        mapper.writeValue(response.getOutputStream(), RecyclingErrors.body(failure));
    }

    @Bean
    org.springframework.web.servlet.config.annotation.WebMvcConfigurer identifiers() {
        return new org.springframework.web.servlet.config.annotation.WebMvcConfigurer() {
            @Override
            public void addFormatters(org.springframework.format.FormatterRegistry registry) {
                registry.addConverter(String.class, UUID.class, RecyclingSecurity::uuid);
            }
        };
    }

    @Bean
    Jackson2ObjectMapperBuilderCustomizer strictInput() {
        return builder -> builder.deserializerByType(UUID.class, new com.fasterxml.jackson.databind.JsonDeserializer<UUID>() {
            @Override
            public UUID deserialize(com.fasterxml.jackson.core.JsonParser parser,
                                    com.fasterxml.jackson.databind.DeserializationContext context) throws IOException {
                String value = parser.getValueAsString();
                if (value != null) {
                    try {
                        return uuid(value);
                    } catch (IllegalArgumentException invalid) {
                        // Fall through to the sanitized input error.
                    }
                }
                return context.reportInputMismatch(UUID.class, "Expected UUID");
            }
        }).postConfigurer(mapper -> mapper.enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION));
    }
}
