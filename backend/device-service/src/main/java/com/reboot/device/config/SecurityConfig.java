package com.reboot.device.config;

import com.reboot.common.security.AccessTokenDecoder;
import com.reboot.device.service.DeviceAccessClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.env.Environment;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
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

    private final DeviceSecurityErrorHandler securityErrorHandler;

    public SecurityConfig(DeviceSecurityErrorHandler securityErrorHandler) {
        this.securityErrorHandler = securityErrorHandler;
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, DeviceAccessClient access,
                                            Environment environment, ObjectProvider<RestTemplateBuilder> builders,
                                            @Value("${device.jwt.secret:}") String secret,
                                            @Value("${device.jwt.oidc-enabled:false}") boolean oidc,
                                            @Value("${device.jwt.issuer:}") String issuer,
                                            @Value("${device.jwt.audience:}") String audience,
                                            @Value("${device.jwt.public-key:}") String publicKey) throws Exception {
        var decoder = AccessTokenDecoder.create(secret, oidc, issuer, audience, publicKey,
                "JWT_SECRET");
        return http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .addFilterBefore(new ReservationFilter(environment,
                                builders.getIfAvailable(RestTemplateBuilder::new),
                                decoder, oidc, access, securityErrorHandler),
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(new DeviceJwtFilter(decoder, access, securityErrorHandler, oidc),
                        UsernamePasswordAuthenticationFilter.class)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(securityErrorHandler)
                        .accessDeniedHandler(securityErrorHandler))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/api/v1/internal/devices/**").hasAnyAuthority(
                                "SCOPE_device:reserve:repair", "SCOPE_device:reserve:donation",
                                "SCOPE_device:transfer:donation", "SCOPE_device:eligibility:donation",
                                "SCOPE_device:reserve:recycling", "SCOPE_device:eligibility:recycling",
                                "SCOPE_device:complete:recycling")
                        .requestMatchers(HttpMethod.GET, "/actuator/health",
                                "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .requestMatchers("/actuator/prometheus").hasAuthority("SCOPE_device:metrics")
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .anyRequest().authenticated())
                .build();
    }
}
