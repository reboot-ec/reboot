package com.reboot.device.exception;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {
    @Test
    void persistenceConflictPreservesCorrelationWithoutDatabaseDetails() {
        try (var ignored = MDC.putCloseable("requestId", "test-52")) {
            var result = new GlobalExceptionHandler().handleConflict();
            assertThat(result.getStatusCode().value()).isEqualTo(409);
            var error = result.getBody().error();
            assertThat(error.code()).isEqualTo("RESOURCE_CONFLICT");
            assertThat(error.requestId()).isEqualTo("test-52");
            assertThat(error.details()).isEmpty();
        }
    }
}
