package com.reboot.identity.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.reboot.identity.CategorySignals;
import com.reboot.identity.dto.*;
import com.reboot.identity.exception.ApiException;
import com.reboot.identity.model.User;
import com.reboot.identity.model.UserStatus;
import com.reboot.identity.repository.UserRepository;
import com.reboot.identity.service.Classification;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.UUID;

@RestController
public class ClassificationController {
    private final Classification classification;
    private final UserRepository users;
    private long minute;
    private int calls;

    public ClassificationController(Classification classification, UserRepository users) {
        this.classification = classification;
        this.users = users;
    }

    @PostMapping("/api/v1/me/account-category")
    public ApiResponseDto<UserResponseDto> select(@AuthenticationPrincipal User actor, @RequestBody JsonNode body) {
        return new ApiResponseDto<>(classification.select(actor.getId(), field(body, "accountCategory")),
                new ApiMetaDto(MDC.get("requestId")));
    }

    @PostMapping("/api/v1/internal/invitation-eligibility")
    public Map<String, Boolean> verify(@RequestBody JsonNode body) {
        limit();
        UUID id;
        try {
            String value = field(body, "targetUserId");
            id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) {
            throw invalidRequest();
        }
        boolean eligible = users.findById(id).filter(user -> user.getStatus() == UserStatus.ACTIVE
                && "ORGANIZATIONAL".equals(user.getAccountCategory())).isPresent();
        CategorySignals.record("invitation", eligible ? "allow" : "deny", "target");
        return Map.of("eligible", eligible);
    }

    private synchronized void limit() {
        long now = System.currentTimeMillis() / 60000;
        if (now != minute) {
            minute = now;
            calls = 0;
        }
        if (++calls > 120) {
            CategorySignals.record("invitation", "deny", "rate_limit");
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT", "Too many requests.");
        }
    }

    private static String field(JsonNode body, String name) {
        if (body.size() != 1 || !body.path(name).isTextual()) throw invalidRequest();
        return body.get(name).textValue();
    }

    private static ApiException invalidRequest() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid request.");
    }
}
