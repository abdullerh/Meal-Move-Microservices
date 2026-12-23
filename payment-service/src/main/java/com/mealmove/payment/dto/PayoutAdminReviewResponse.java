package com.mealmove.payment.dto;

import com.mealmove.payment.model.PayoutAdminReview;
import com.mealmove.payment.model.PayoutAdminReviewStatus;

import java.time.Instant;
import java.util.UUID;

public record PayoutAdminReviewResponse(
        UUID id,
        UUID accountId,
        String ownerReason,
        PayoutAdminReviewStatus status,
        String callNote,
        UUID decidedBy,
        Instant decidedAt,
        Instant createdAt) {

    public static PayoutAdminReviewResponse from(PayoutAdminReview r) {
        return new PayoutAdminReviewResponse(
                r.getId(), r.getAccountId(), r.getOwnerReason(), r.getStatus(),
                r.getCallNote(), r.getDecidedBy(), r.getDecidedAt(), r.getCreatedAt());
    }
}
