// ===== dto/RegisterRequest.java =====
package com.mealmove.authorization.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank @Email @Size(max = 254) String email,
        @NotBlank
        @Pattern(regexp = "^\\+[1-9]\\d{7,14}$",
                message = "Phone must be in international format, e.g. +2348012345678")
        String phone,
        @NotBlank @Size(min = 8, max = 72) String password,
        @NotBlank @Size(max = 150) String fullName) {
}