package com.reboot.donation;

import com.reboot.common.web.ApiErrors;
import com.reboot.donation.DonationService.Error;
import com.reboot.donation.DonationService.Failure;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;

@RestControllerAdvice
class DonationErrors {
    record ErrorBody(String code,String message,List<String> details,String requestId) {}
    record Envelope(ErrorBody error) {}

    static Envelope body(Failure failure) {
        if (failure.status()==401 || failure.status()==403) Signals.count("authorization","denied");
        if (failure.status()==409) io.micrometer.core.instrument.Metrics.counter(
                "donation.acceptance.conflicts","reason",failure.code.name()).increment();
        String message = switch (failure.code) {
            case VERSION_CONFLICT -> "Reload donation.";
            case OPERATION_PENDING -> "Retry with the original command key.";
            case EVIDENCE_MISMATCH -> "Provider evidence requires review.";
            default -> failure.code.name().replace('_',' ');
        };
        return new Envelope(new ErrorBody(failure.code.name(),message,List.of(),ApiErrors.requestId()));
    }

    @ExceptionHandler(Failure.class)
    ResponseEntity<Envelope> business(Failure failure) {
        return ResponseEntity.status(failure.status()).body(body(failure));
    }

    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class,
            org.springframework.web.bind.MissingRequestHeaderException.class,
            org.springframework.web.HttpMediaTypeNotSupportedException.class})
    ResponseEntity<Envelope> invalid() { return business(new Failure(Error.BAD_REQUEST)); }

    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    ResponseEntity<Envelope> competing() { return business(new Failure(Error.OPERATION_PENDING)); }

    @ExceptionHandler({org.springframework.web.servlet.resource.NoResourceFoundException.class,
            org.springframework.web.servlet.NoHandlerFoundException.class})
    ResponseEntity<Envelope> absent() { return business(new Failure(Error.NOT_FOUND)); }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Envelope> unexpected() {
        Signals.alert("request","INTERNAL_ERROR");
        return business(new Failure(Error.INTERNAL_ERROR));
    }
}
