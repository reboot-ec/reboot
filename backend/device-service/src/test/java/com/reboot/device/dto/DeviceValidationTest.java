package com.reboot.device.dto;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DeviceValidationTest {
    @Test
    void validatesBoundariesAndRequiredFields() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();
            assertThat(validator.validate(new DeviceConditionUpdateRequest(null))).hasSize(1);
            assertThat(validator.validate(new DeviceCreateRequest(" ", null, null, null, null, null))).hasSize(1);
            assertThat(validator.validate(new DeviceUpdateRequest(null, null, null, null, null))).isEmpty();
            assertInvalidFields(validator, new DeviceUpdateRequest(" ", " ", " ", " ", " "));

            String type = "a".repeat(60);
            String name = "b".repeat(100);
            String serial = "c".repeat(128);
            String text = "d".repeat(2000);
            assertThat(validator.validate(new DeviceCreateRequest(type, name, name, serial, text, null))).isEmpty();
            assertThat(validator.validate(new DeviceUpdateRequest(type, name, name, serial, text))).isEmpty();
            assertInvalidFields(validator, new DeviceCreateRequest(type+"x", name+"x", name+"x", serial+"x", text+"x", null));
            assertInvalidFields(validator, new DeviceUpdateRequest(type+"x", name+"x", name+"x", serial+"x", text+"x"));
        }
    }

    private void assertInvalidFields(Validator validator, Object request) {
        assertThat(validator.validate(request)).extracting(v -> v.getPropertyPath().toString())
                .containsExactlyInAnyOrder("deviceType", "brand", "model", "serialNumber", "description");
    }
}
