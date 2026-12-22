// ===== dto/LoginRequest.java =====
package com.mealmove.authorization.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @NotBlank @Size(max = 254, message = "Email must be a valid email address")
        @NotNull (message = "Email cannot be empty")
        String email,
        @NotBlank @Size(max = 128, message = "Password is required")
        @NotNull (message = "Password cannot be empty")
        String password) {
}