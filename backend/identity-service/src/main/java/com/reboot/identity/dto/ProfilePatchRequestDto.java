package com.reboot.identity.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Schema(description = "Fields that may be changed in the authenticated profile")
public class ProfilePatchRequestDto {
    @com.fasterxml.jackson.annotation.JsonIgnore
    private boolean classificationAttempt;

    @com.fasterxml.jackson.annotation.JsonAnySetter
    public void checkField(String field, Object ignored) {
        if (java.util.Set.of("accountCategory", "classificationStatus", "firstSelectionEligible").contains(field)) {
            classificationAttempt = true;
        }
    }


    @Email
    @Size(max = 255)
    private String email;

    @Size(min = 1, max = 255)
    private String fullName;
}
