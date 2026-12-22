package com.reboot.repair;

class RepairException extends RuntimeException {
    private final String code;

    RepairException(String code) {
        super(code);
        this.code = code;
    }

    int status() {
        return switch (code) {
            case "BAD_REQUEST" -> 400;
            case "UNAUTHORIZED" -> 401;
            case "FORBIDDEN" -> 403;
            case "NOT_FOUND" -> 404;
            case "ACTIVE_REPAIR", "INVALID_TRANSITION", "QUOTE_MISMATCH", "VERSION_CONFLICT",
                    "IDEMPOTENCY_CONFLICT", "CREATION_ABANDONED", "DEVICE_ARCHIVED",
                    "DEVICE_RESERVED", "RESERVATION_CLOSED" -> 409;
            case "VALIDATION_FAILED", "INELIGIBLE_SHOP" -> 422;
            case "WORKLOAD_DENIED", "DEPENDENCY_UNAVAILABLE", "CREATION_PENDING", "RESERVATION_INCONSISTENT" -> 503;
            default -> 500;
        };
    }

    String getCode() {
        return code;
    }
}
