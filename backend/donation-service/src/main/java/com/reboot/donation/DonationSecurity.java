package com.reboot.donation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.reboot.common.security.AccessTokenDecoder;
import jakarta.servlet.http.HttpServletResponse;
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

@Configuration
class DonationSecurity {
    @Bean
    JwtDecoder jwtDecoder(@Value("${JWT_SECRET:}") String secret,
                          @Value("${donation.oidc-enabled:false}") boolean oidc,
                          @Value("${donation.oidc-issuer:}") String issuer,
                          @Value("${donation.oidc-audience:}") String audience,
                          @Value("${donation.oidc-public-key:}") String key) {
        var decoder = AccessTokenDecoder.create(secret, oidc, issuer, audience, key, "JWT_SECRET");
        return token -> {
            try {
                var jwt = decoder.decode(token);
                if (jwt.getSubject() == null || jwt.getSubject().isBlank()) throw new IllegalArgumentException();
                if (!oidc) DonationSecurity.uuid(jwt.getSubject());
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
        cors.setAllowedHeaders(List.of("Authorization","Content-Type","X-Request-Id","Idempotency-Key"));
        cors.setExposedHeaders(List.of("X-Request-Id","Location"));
        cors.setAllowedMethods(List.of("GET","POST"));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/donations/**", cors);
        org.springframework.security.web.AuthenticationEntryPoint unauthorized =
                (req, res, ex) -> fail(res, mapper, "UNAUTHORIZED");
        return http.csrf(csrf -> csrf.disable()).cors(c -> c.configurationSource(source))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/v3/api-docs/**",
                                "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/actuator/prometheus").hasAuthority("SCOPE_donation:metrics")
                        .requestMatchers("/api/v1/donations", "/api/v1/donations/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o.jwt(j -> {}).authenticationEntryPoint(unauthorized))
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler((req,res,ex) -> fail(res,mapper,"FORBIDDEN")))
                .build();
    }

    private void fail(HttpServletResponse response, ObjectMapper mapper, String code) throws IOException {
        var failure = new DonationService.Failure(DonationService.Error.valueOf(code));
        if (failure.status() == 401) response.setHeader("WWW-Authenticate", "Bearer");
        response.setStatus(failure.status());
        response.setContentType("application/json");
        mapper.writeValue(response.getOutputStream(), DonationErrors.body(failure));
    }

    static java.util.UUID uuid(String value) {
        var id = java.util.UUID.fromString(value);
        if (!id.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException("Expected UUID");
        return id;
    }

    @Bean
    org.springframework.web.servlet.config.annotation.WebMvcConfigurer identifiers() {
        return new org.springframework.web.servlet.config.annotation.WebMvcConfigurer() {
            @Override
            public void addFormatters(org.springframework.format.FormatterRegistry registry) {
                registry.addConverter(String.class, java.util.UUID.class, DonationSecurity::uuid);
            }
        };
    }

    @Bean
    Jackson2ObjectMapperBuilderCustomizer strictInput() {
        return builder -> builder.deserializerByType(java.util.UUID.class,
                new com.fasterxml.jackson.databind.JsonDeserializer<java.util.UUID>() {
                    @Override
                    public java.util.UUID deserialize(com.fasterxml.jackson.core.JsonParser parser,
                            com.fasterxml.jackson.databind.DeserializationContext context) throws java.io.IOException {
                        String value = parser.getValueAsString();
                        if (value != null) {
                            try {
                                return uuid(value);
                            } catch (IllegalArgumentException invalid) {
                                // Fall through to the same sanitized input error as a non-string value.
                            }
                        }
                        return context.reportInputMismatch(java.util.UUID.class, "Expected UUID");
                    }
                }).postConfigurer(mapper -> {
            mapper.enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            for (var type : List.of(CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.Boolean)) {
                mapper.coercionConfigFor(LogicalType.Textual).setCoercion(type, CoercionAction.Fail);
            }
            mapper.coercionConfigFor(LogicalType.Integer)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.String, CoercionAction.Fail);
        });
    }
}
