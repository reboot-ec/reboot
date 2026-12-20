package com.reboot.publication.dto;

import java.util.List;

public record ApiErrorResponse(ErrorBody error) {
    public record ErrorBody(String code, String message, List<String> details, String requestId) {
    }
}
