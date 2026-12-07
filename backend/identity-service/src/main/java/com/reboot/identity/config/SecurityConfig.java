package com.reboot.identity.config;

import com.reboot.identity.repository.UserRepository;
import com.reboot.identity.service.JwtService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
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

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration authConfig) throws Exception {
        return authConfig.getAuthenticationManager();
    }
}
