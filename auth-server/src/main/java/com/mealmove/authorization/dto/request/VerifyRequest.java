// ===== dto/VerifyRequest.java =====
package com.mealmove.authorization.dto.request;

import com.mealmove.authorization.enums.OtpChannel;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record VerifyRequest(
        @NotNull OtpChannel channel,
        @NotNull @Pattern(regexp = "^\\d{6}$", message = "Code must be 6 digits") String code) {
}