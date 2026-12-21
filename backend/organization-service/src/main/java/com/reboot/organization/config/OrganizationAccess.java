package com.reboot.organization.config;

import com.reboot.organization.CategorySignals;
import com.reboot.organization.exception.ApiException;
import com.reboot.organization.service.IdentityProfileClient;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Component
public class OrganizationAccess implements WebMvcConfigurer, HandlerInterceptor {
    private final IdentityProfileClient identity;

    public OrganizationAccess(IdentityProfileClient identity) { this.identity = identity; }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/organizations/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof org.springframework.web.method.HandlerMethod method)
                || java.util.Arrays.stream(method.getMethodParameters()).noneMatch(
                        param -> param.getParameterType() == JwtPrincipal.class)) return true;
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtPrincipal principal)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required.");
        }
        var profile = principal.profile();
        if (profile == null) {
            try {
                profile = identity.resolve(request.getHeader("Authorization").substring(7).trim());
            } catch (org.springframework.web.client.HttpClientErrorException.Unauthorized invalid) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required.");
            } catch (org.springframework.web.client.HttpClientErrorException.Forbidden forbidden) {
                throw denied("identity");
            } catch (RuntimeException failure) {
                throw unavailable();
            }
        }
        if (profile == null || !principal.userId().equals(profile.id()) || profile.status() == null) throw unavailable();
        String state = profile.classificationStatus();
        if ("PENDING".equals(state) || "CONFLICT".equals(state) || !"ACTIVE".equals(profile.status())) {
            throw denied("CONFLICT".equals(state) ? "conflict" : "inactive_or_pending");
        }
        if (!"VERIFIED".equals(state)) throw unavailable();
        if ("INDIVIDUAL".equals(profile.accountCategory())) throw denied("individual");
        if (!"ORGANIZATIONAL".equals(profile.accountCategory())) throw unavailable();
        CategorySignals.record("organization", "allow", "organizational");
        return true;
    }

    private ApiException unavailable() {
        CategorySignals.record("organization", "error", "identity");
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE", "Identity unavailable.");
    }

    private ApiException denied(String reason) {
        CategorySignals.record("organization", "deny", reason);
        return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access is forbidden.");
    }
}
