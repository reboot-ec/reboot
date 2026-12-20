package com.reboot.common.web;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.MDC;
import org.springframework.validation.Errors;

import java.util.List;
import java.util.UUID;

public final class ApiErrors {
    private ApiErrors() {}

    public static String requestId() {
        String id = MDC.get("requestId");
        return id == null ? UUID.randomUUID().toString() : id;
    }

    public static List<String> fields(Errors errors) {
        return errors.getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .toList();
    }

    public static List<String> violations(ConstraintViolationException exception) {
        return exception.getConstraintViolations().stream()
                .map(violation -> violation.getPropertyPath() + ": " + violation.getMessage())
                .toList();
    }
}
