// ===== dto/ResendRequest.java =====
package com.mealmove.authorization.dto.request;

import com.mealmove.authorization.enums.OtpChannel;
import jakarta.validation.constraints.NotNull;

public record ResendRequest(@NotNull OtpChannel channel) {
}