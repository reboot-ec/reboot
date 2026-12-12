package com.reboot.device.exception;

import org.springframework.http.HttpStatus;

public class DeviceNotFoundException extends DeviceApiException {

    public DeviceNotFoundException() {
        super(HttpStatus.NOT_FOUND, "NOT_FOUND", "The requested device was not found.");
    }
}
