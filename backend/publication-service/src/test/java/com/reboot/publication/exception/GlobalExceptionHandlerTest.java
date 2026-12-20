package com.reboot.publication.exception;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GlobalExceptionHandlerTest {
    @Test
    void specificHandlerWinsAndPreservesErrorContract() throws Exception {
        var exception = new PublicationApiException(HttpStatus.CONFLICT, "DEVICE_INELIGIBLE",
                "Device is not active.", List.of("deviceId"));
        var resolver = new ExceptionHandlerMethodResolver(GlobalExceptionHandler.class);
        assertEquals("handleApiException", resolver.resolveMethod(exception).getName());
        try (var ignored = MDC.putCloseable("requestId", "request-1")) {
            var response = new GlobalExceptionHandler().handleApiException(exception);
            assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
            var mapper = new ObjectMapper();
            assertEquals(mapper.readTree("""
                    {"error":{"code":"DEVICE_INELIGIBLE","message":"Device is not active.",
                    "details":["deviceId"],"requestId":"request-1"}}
                    """), mapper.valueToTree(response.getBody()));
        }
    }
}
