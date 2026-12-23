package com.mealmove.payment.dto;

import jakarta.validation.constraints.Size;

/**
 * Admin's approval of a name-mismatch review. No code: the owner has already SMS-confirmed
 * the account. A call to the owner is optional; if made, record a short note.
 */
public record ApproveReviewRequest(
        @Size(max = 500) String callNote) {}
