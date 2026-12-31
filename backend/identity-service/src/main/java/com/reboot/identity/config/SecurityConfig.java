package com.reboot.identity.config;

import com.reboot.identity.repository.UserRepository;
import com.reboot.identity.service.JwtService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final CustomSecurityHandlers customSecurityHandlers;

    @Value("${cors.allowed-origins:http://localhost:3000,http://localhost:5173}")
    private String allowedOrigins;

    public SecurityConfig(CustomSecurityHandlers customSecurityHandlers) {
        this.customSecurityHandlers = customSecurityHandlers;
    }

    private static final String[] PUBLIC_ENDPOINTS = {
            "/actuator/health",
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html"
    };

    private static final String[] LEGACY_PUBLIC_ENDPOINTS = {
            "/api/v1/identity/register",
            "/api/v1/identity/login",
            "/api/v1/identity/refresh",
            "/api/v1/identity/password-reset-requests",
            "/api/v1/identity/password-reset-confirmations"
    };

    @Bean
    @org.springframework.core.annotation.Order(1)
    public SecurityFilterChain invitationChain(HttpSecurity http,
            org.springframework.boot.web.client.RestTemplateBuilder builder,
            @Value("${invitation.issuer:}") String issuer,
            @Value("${invitation.jwks-uri:}") String jwks,
            @Value("${invitation.audience:}") String audience,
            @Value("${invitation.subject:}") String subject,
            @Value("${invitation.client-id:}") String client) throws Exception {
        http.securityMatcher("/api/v1/internal/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(customSecurityHandlers))
                .authorizeHttpRequests(auth -> auth.requestMatchers(org.springframework.http.HttpMethod.POST,
                        "/api/v1/internal/invitation-eligibility").hasAuthority("SCOPE_invitation:verify")
                        .anyRequest().denyAll());
        if (List.of(issuer, jwks, audience, subject, client).stream().noneMatch(String::isBlank)) {
            var decoder = OidcAuthentication.buildDecoder(builder, issuer, jwks, "", audience);
            http.oauth2ResourceServer(server -> server.authenticationEntryPoint(customSecurityHandlers)
                    .jwt(jwt -> jwt.decoder(raw -> {
                        var token = decoder.decode(raw);
                        var now = java.time.Instant.now();
                        if (!(token.getClaims().get("scope") instanceof String scopes)
                                || !java.util.Arrays.asList(scopes.split(" ")).contains("invitation:verify")
                                || !subject.equals(token.getSubject()) || !client.equals(token.getClaimAsString("azp"))
                                || token.getIssuedAt() == null || token.getIssuedAt().isAfter(now)
                                || !token.getExpiresAt().isAfter(now)
                                || token.getExpiresAt().isAfter(token.getIssuedAt().plusSeconds(300))) {
                            throw new org.springframework.security.oauth2.jwt.BadJwtException("Invalid service token");
                        }
                        return token;
                    })));
        }
        return http.build();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                  ObjectProvider<OidcAuthentication> oidcProvider,
                                                  ObjectProvider<JwtService> jwtService,
                                                  UserRepository users) throws Exception {
        OidcAuthentication oidc = oidcProvider.getIfAvailable();
        http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(customSecurityHandlers)
                        .accessDeniedHandler(customSecurityHandlers)
                )
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(PUBLIC_ENDPOINTS).permitAll();
                    auth.requestMatchers("/actuator/prometheus").hasAuthority("SCOPE_identity:metrics");
                    if (oidc == null) {
                        auth.requestMatchers(LEGACY_PUBLIC_ENDPOINTS).permitAll();
                    } else {
                        auth.requestMatchers(LEGACY_PUBLIC_ENDPOINTS).denyAll()
                                .requestMatchers("/api/v1/identity/logout", "/api/v1/identity/me/password").denyAll();
                    }
                    auth.anyRequest().authenticated();
                });

        if (oidc == null) {
            http.addFilterBefore(new JwtAuthenticationFilter(jwtService.getObject(), users),
                    UsernamePasswordAuthenticationFilter.class);
        } else {
            http.oauth2ResourceServer(server -> server.authenticationEntryPoint(customSecurityHandlers)
                    .accessDeniedHandler(customSecurityHandlers)
                    .jwt(jwt -> jwt.decoder(oidc.decoder()).jwtAuthenticationConverter(oidc)));
        }

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        List<String> origins = Arrays.asList(allowedOrigins.split(","));
        configuration.setAllowedOrigins(origins);
        configuration.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(Arrays.asList("Authorization", "Content-Type", "X-Request-Id"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

}
