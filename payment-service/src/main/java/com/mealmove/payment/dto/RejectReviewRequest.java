package com.mealmove.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Admin's rejection of a name-mismatch review. The reason is shown to the owner. */
public record RejectReviewRequest(
        @NotBlank @Size(max = 500) String reason) {}
