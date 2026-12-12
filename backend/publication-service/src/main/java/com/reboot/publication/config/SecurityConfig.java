package com.reboot.publication.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain publicationSecurityFilterChain(
            HttpSecurity http, com.reboot.publication.service.PublicationAccessClient access,
            PublicationSecurityErrorHandler errors,
            @Value("${publication.jwt.secret:}") String secret,
            @Value("${publication.jwt.oidc-enabled:false}") boolean oidc,
            @Value("${publication.jwt.issuer:}") String issuer,
            @Value("${publication.jwt.audience:}") String audience,
            @Value("${publication.jwt.public-key:}") String publicKey) throws Exception {
        JwtDecoder decoder = PublicationJwtDecoder.create(secret, oidc, issuer, audience, publicKey);
        return http
                .csrf(csrf -> csrf.disable())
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
                        .anyRequest().authenticated())
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint(errors)
                        .accessDeniedHandler(errors)
                        .jwt(jwt -> jwt.decoder(decoder)
                                .jwtAuthenticationConverter(new PublicationJwtAuthenticationConverter(access, oidc))))
                .build();
    }
}
