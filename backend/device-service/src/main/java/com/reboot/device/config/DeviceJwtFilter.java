package com.reboot.device.config;

import com.reboot.device.exception.DeviceApiException;
import com.reboot.device.service.DeviceAccessClient;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import com.reboot.common.security.RoleAuthorities;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

final class DeviceJwtFilter extends OncePerRequestFilter {

    private final DefaultBearerTokenResolver bearer = new DefaultBearerTokenResolver();
    private final JwtDecoder decoder;
    private final DeviceAccessClient access;
    private final DeviceSecurityErrorHandler errors;
    private final boolean oidc;

    DeviceJwtFilter(JwtDecoder decoder, DeviceAccessClient access, DeviceSecurityErrorHandler errors, boolean oidc) {
        this.decoder = decoder;
        this.access = access;
        this.errors = errors;
        this.oidc = oidc;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.equals("/api/v1/devices") && !path.startsWith("/api/v1/devices/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            String token = bearer.resolve(request);
            if (token != null) {
                var jwt = decoder.decode(token);
                UUID subject = oidc ? null : UUID.fromString(jwt.getSubject());
                var profile = access.profile(token);
                if (subject != null && !subject.equals(profile.id())) {
                    throw new DeviceApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                            "DEPENDENCY_UNAVAILABLE", "Identity subject mismatch.");
                }
                var authorities = RoleAuthorities.fromRoles(profile.roles());
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                        new DevicePrincipal(profile.id(), profile.email(), profile.accountCategory()), token, authorities));
                SecurityContextHolder.setContext(context);
            }
        } catch (JwtException | OAuth2AuthenticationException | IllegalArgumentException exception) {
            reject(request, response);
            return;
        } catch (DeviceApiException exception) {
            if (exception.getStatus().value() == 503) {
                errors.dependencyUnavailable(response);
            } else if (exception.getStatus().value() == 403) {
                errors.handle(request, response, new org.springframework.security.access.AccessDeniedException("Forbidden"));
            } else {
                reject(request, response);
            }
            return;
        }
        chain.doFilter(request, response);
    }

    private void reject(HttpServletRequest request, HttpServletResponse response) throws IOException, ServletException {
        SecurityContextHolder.clearContext();
        errors.commence(request, response, new BadCredentialsException("Invalid bearer token."));
    }
}
