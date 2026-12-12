package com.reboot.device.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reboot.device.dto.ApiErrorResponse;
import com.reboot.device.dto.ApiErrorResponse.ErrorBody;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@Component
public class DeviceSecurityErrorHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    private final ObjectMapper objectMapper;

    public DeviceSecurityErrorHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         org.springframework.security.core.AuthenticationException exception)
            throws IOException, ServletException {
        response.setHeader("WWW-Authenticate", "Bearer");
        writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED",
                "Authentication is required or invalid.");
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException exception) throws IOException, ServletException {
        writeError(response, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN", "Access is forbidden.");
    }

    void dependencyUnavailable(HttpServletResponse response) throws IOException {
        writeError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                "Access could not be verified.");
    }

    private void writeError(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        String requestId = MDC.get("requestId");
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
        }
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(),
                new ApiErrorResponse(new ErrorBody(code, message, List.of(), requestId)));
    }
}
