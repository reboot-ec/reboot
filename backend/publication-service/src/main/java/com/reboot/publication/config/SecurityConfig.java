package com.reboot.publication.config;

import com.reboot.common.security.AccessTokenDecoder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
public class SecurityConfig {

    @Value("${cors.allowed-origins}")
    private String allowedOrigins;

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList());
        configuration.setAllowedMethods(List.of("GET", "POST", "PATCH", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Request-Id"));
        configuration.setExposedHeaders(List.of("X-Request-Id"));
        configuration.setAllowCredentials(true);
        configuration.validateAllowCredentials();
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    @Bean
    @org.springframework.core.annotation.Order(1)
    SecurityFilterChain donationChain(HttpSecurity http, org.springframework.core.env.Environment env,
            org.springframework.beans.factory.ObjectProvider<org.springframework.boot.web.client.RestTemplateBuilder> builders,
            PublicationSecurityErrorHandler errors) throws Exception {
        return http.securityMatcher(new OrRequestMatcher(
                        new AntPathRequestMatcher("/api/v1/internal/publications/*/donation-eligibility"),
                        new AntPathRequestMatcher("/api/v1/internal/publications/*/donation-holds/**")))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new DonationFilter(env,
                        builders.getIfAvailable(org.springframework.boot.web.client.RestTemplateBuilder::new), errors),
                        org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers("/api/v1/internal/publications/*/donation-eligibility")
                        .hasAuthority("SCOPE_publication:eligibility:donation")
                        .requestMatchers("/api/v1/internal/publications/*/donation-holds/*/closure")
                        .hasAuthority("SCOPE_publication:close:donation")
                        .requestMatchers("/api/v1/internal/publications/*/donation-holds/*")
                        .hasAuthority("SCOPE_publication:hold:donation")
                        .anyRequest().denyAll()).build();
    }

    @Bean
    @org.springframework.core.annotation.Order(2)
    SecurityFilterChain recyclingChain(HttpSecurity http, org.springframework.core.env.Environment env,
            org.springframework.beans.factory.ObjectProvider<org.springframework.boot.web.client.RestTemplateBuilder> builders,
            PublicationSecurityErrorHandler errors) throws Exception {
        return http.securityMatcher(new OrRequestMatcher(
                        new AntPathRequestMatcher("/api/v1/internal/publications/*/recycling-eligibility"),
                        new AntPathRequestMatcher("/api/v1/internal/publications/*/recycling-holds/**"),
                        new AntPathRequestMatcher("/api/v1/internal/publications/devices/*/recycling-holds/*/closure")))
                .csrf(csrf -> csrf.disable()).sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new RecyclingFilter(env, builders.getIfAvailable(org.springframework.boot.web.client.RestTemplateBuilder::new), errors),
                        org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers("/api/v1/internal/publications/*/recycling-eligibility").hasAuthority("SCOPE_publication:eligibility:recycling")
                        .requestMatchers("/api/v1/internal/publications/*/recycling-holds/*/closure").hasAuthority("SCOPE_publication:close:recycling")
                        .requestMatchers("/api/v1/internal/publications/*/recycling-holds/*").hasAuthority("SCOPE_publication:hold:recycling")
                        .requestMatchers("/api/v1/internal/publications/devices/*/recycling-holds/*/closure").hasAuthority("SCOPE_publication:close:recycling")
                        .anyRequest().denyAll()).build();
    }

    @Bean
    SecurityFilterChain publicationSecurityFilterChain(
            HttpSecurity http, com.reboot.publication.service.PublicationAccessClient access,
            PublicationSecurityErrorHandler errors,
            @Value("${publication.jwt.secret:}") String secret,
            @Value("${publication.jwt.oidc-enabled:false}") boolean oidc,
            @Value("${publication.jwt.issuer:}") String issuer,
            @Value("${publication.jwt.audience:}") String audience,
            @Value("${publication.jwt.public-key:}") String publicKey) throws Exception {
        JwtDecoder decoder = AccessTokenDecoder.create(secret, oidc, issuer, audience, publicKey,
                "PUBLICATION_JWT_SECRET");
        return http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(errors)
                        .accessDeniedHandler(errors))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, "/api/v1/publications/mine").authenticated()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness",
                                "/actuator/health/readiness", "/v3/api-docs/**", "/swagger-ui/**",
                                "/swagger-ui.html", "/api/v1/publications", "/api/v1/publications/{publicationId}")
                        .permitAll()
                        .requestMatchers("/actuator/prometheus").hasAuthority("SCOPE_publication:metrics")
                        .requestMatchers("/api/v1/internal/**").denyAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint(errors)
                        .accessDeniedHandler(errors)
                        .jwt(jwt -> jwt.decoder(decoder)
                                .jwtAuthenticationConverter(new PublicationJwtAuthenticationConverter(access, oidc))))
                .build();
    }
}
