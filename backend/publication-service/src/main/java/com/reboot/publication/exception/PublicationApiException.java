package com.reboot.publication.exception;

import org.springframework.http.HttpStatus;

import java.util.List;

public class PublicationApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final List<String> details;

    public PublicationApiException(HttpStatus status, String code, String message) {
        this(status, code, message, List.of());
    }

    public PublicationApiException(HttpStatus status, String code, String message, List<String> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = List.copyOf(details);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public List<String> getDetails() {
        return details;
    }
}
