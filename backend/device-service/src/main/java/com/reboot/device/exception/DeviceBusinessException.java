package com.reboot.device.exception;

import org.springframework.http.HttpStatus;

public class DeviceBusinessException extends DeviceApiException {

    public DeviceBusinessException(String code, String message) {
        super(HttpStatus.CONFLICT, code, message);
    }
}
