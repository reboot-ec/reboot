package com.reboot.recycling;

import com.reboot.common.web.ApiErrors;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;

@RestControllerAdvice
class RecyclingErrors {
    record ErrorBody(String code, String message, List<String> details, String requestId) {}
    record Envelope(ErrorBody error) {}

    static Envelope body(RecyclingService.Failure failure) {
        String message = switch (failure.code) {
            case VERSION_CONFLICT -> "Reload the recycling request.";
            case OPERATION_PENDING -> "Retry with the original command key.";
            case DEPENDENCY_UNAVAILABLE -> "A required service is unavailable.";
            default -> failure.code.name().replace('_', ' ');
        };
        return new Envelope(new ErrorBody(failure.code.name(), message, List.of(), ApiErrors.requestId()));
    }

    @ExceptionHandler(RecyclingService.Failure.class)
    ResponseEntity<Envelope> business(RecyclingService.Failure failure) {
        return ResponseEntity.status(failure.status()).body(body(failure));
    }

    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class,
            MissingRequestHeaderException.class,
            org.springframework.web.HttpMediaTypeNotSupportedException.class})
    ResponseEntity<Envelope> invalid() {
        return business(new RecyclingService.Failure(RecyclingService.Error.BAD_REQUEST));
    }

    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    ResponseEntity<Envelope> competing() {
        return business(new RecyclingService.Failure(RecyclingService.Error.OPERATION_PENDING));
    }

    @ExceptionHandler({org.springframework.web.servlet.resource.NoResourceFoundException.class,
            org.springframework.web.servlet.NoHandlerFoundException.class})
    ResponseEntity<Envelope> absent() {
        return business(new RecyclingService.Failure(RecyclingService.Error.NOT_FOUND));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Envelope> unexpected() {
        return business(new RecyclingService.Failure(RecyclingService.Error.INTERNAL_ERROR));
    }
}
