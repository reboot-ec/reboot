package com.reboot.donation;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RequestIdFilter extends OncePerRequestFilter {
    @Value("${donation.budget-ms:30000}") private long budget;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id = request.getHeader("X-Request-Id");
        if (id == null || !id.matches("[a-zA-Z0-9._-]{1,128}")) id = UUID.randomUUID().toString();
        try (var ignored = MDC.putCloseable("requestId", id)) {
            Dependencies.DEADLINE.set(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budget));
            response.setHeader("X-Request-Id", id);
            chain.doFilter(request, response);
        } finally {
            Dependencies.DEADLINE.remove();
        }
    }
}
