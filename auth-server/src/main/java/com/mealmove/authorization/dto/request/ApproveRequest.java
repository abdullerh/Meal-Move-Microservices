package com.mealmove.authorization.dto.request;

import com.mealmove.authorization.enums.VerificationLevel;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The admin may approve at a different level than requested (e.g. downgrade to BASIC). */
public record ApproveRequest(@NotNull VerificationLevel grantedLevel, @Size(max = 1000) String notes) {
}