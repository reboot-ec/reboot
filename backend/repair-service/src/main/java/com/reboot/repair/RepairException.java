package com.reboot.repair;

class RepairException extends RuntimeException {
    private final String code;

    RepairException(String code) {
        super(code);
        this.code = code;
    }

    String getCode() {
        return code;
    }
}
