package com.reboot.repair;

import com.reboot.common.web.ApiErrors;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;

@RestControllerAdvice
class RepairErrors {
    static Api.Failure body(RepairException failure) {
        String message = switch (failure.getCode()) {
            case "VERSION_CONFLICT" -> "Reload the repair.";
            case "CREATION_PENDING" -> "Retry with the same Idempotency-Key.";
            case "RESERVATION_INCONSISTENT" -> "Reservation verification requires review.";
            default -> failure.getCode().replace('_', ' ');
        };
        return new Api.Failure(new Api.ErrorBody(failure.getCode(), message, List.of(), ApiErrors.requestId()));
    }

    @ExceptionHandler(RepairException.class)
    ResponseEntity<Api.Failure> business(RepairException failure) {
        return ResponseEntity.status(failure.status()).body(body(failure));
    }

    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class,
            org.springframework.web.bind.MissingRequestHeaderException.class,
            org.springframework.web.HttpMediaTypeNotSupportedException.class})
    ResponseEntity<Api.Failure> invalid() {
        return business(new RepairException("BAD_REQUEST"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Api.Failure> unexpected() {
        return business(new RepairException("INTERNAL_ERROR"));
    }
}
