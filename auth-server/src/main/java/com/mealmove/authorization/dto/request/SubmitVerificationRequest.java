package com.mealmove.authorization.dto.request;

import com.mealmove.authorization.dto.DocumentRef;
import com.mealmove.authorization.enums.RoleName;
import com.mealmove.authorization.enums.VehicleType;
import com.mealmove.authorization.enums.VerificationLevel;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public record SubmitVerificationRequest(
        @NotNull RoleName role,                 // VENDOR or RIDER only - checked in the service
        @NotNull VerificationLevel requestedLevel,
        @NotEmpty @Valid List<DocumentRef> documents,
        // the hash of the agreement_versions row the applicant was shown and accepted
        @NotBlank String agreementVersionHash,
        VehicleType vehicleType) {
}