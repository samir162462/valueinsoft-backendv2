package com.example.valueinsoftbackend.Model.Request;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.*;

/** Personal signup only. Legacy safe role/branch values remain accepted. */
public record PublicRegistrationRequest(
        @NotBlank String userName,
        @NotBlank @Size(min = 8, message = "Password must be at least 8 characters") String userPassword,
        @NotBlank @Email String email,
        @JsonAlias("role") @Pattern(regexp = "Client", message = "Public signup role must be Client") String userRole,
        @NotBlank String firstName,
        @NotBlank String lastName,
        @PositiveOrZero Integer gender,
        @NotBlank String userPhone,
        @Min(0) @Max(value = 0, message = "Public signup cannot assign a branch") Integer branchId,
        String imgFile) {
    public PublicRegistrationRequest {
        userName = userName == null ? null : userName.strip();
        email = email == null ? null : email.strip();
        gender = gender == null ? 0 : gender;
        branchId = branchId == null ? 0 : branchId;
    }
}

