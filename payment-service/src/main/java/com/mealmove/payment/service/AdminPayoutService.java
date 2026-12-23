package com.mealmove.payment.service;

import com.mealmove.payment.dto.ApproveReviewRequest;
import com.mealmove.payment.dto.PayoutAdminReviewResponse;
import com.mealmove.payment.dto.RejectReviewRequest;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.PayoutAdminReview;
import com.mealmove.payment.model.PayoutAdminReviewStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PayoutAdminReviewRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.repository.RestaurantPayoutLockRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Admin adjudication of name-mismatch payout reviews. Reviews are only opened AFTER the
 * owner has SMS-confirmed the account, so there is no code to type here. A phone call is
 * optional; if one happens, record it in call_note.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminPayoutService {

    private final PayoutAdminReviewRepository reviews;
    private final RestaurantPayoutAccountRepository accounts;
    private final RestaurantPayoutLockRepository locks;
    private final PayoutLifecycleService lifecycle;
    private final PaystackClient paystack;
    private final OutboxWriter outbox;
    private final Clock clock;

    @Autowired
    @Lazy
    private AdminPayoutService self;

    public List<PayoutAdminReviewResponse> listOpen() {
        return reviews.findByStatusOrderByCreatedAtAsc(PayoutAdminReviewStatus.OPEN).stream()
                .map(PayoutAdminReviewResponse::from)
                .toList();
    }

    public PayoutAdminReviewResponse approve(UUID adminUserId, UUID reviewId,
                                             ApproveReviewRequest body) {
        PayoutAdminReview review = self.applyApproval(adminUserId, reviewId, body);
        return PayoutAdminReviewResponse.from(review);
    }

    public PayoutAdminReviewResponse reject(UUID adminUserId, UUID reviewId,
                                            RejectReviewRequest body) {
        Decision d = self.applyRejection(adminUserId, reviewId, body);
        deactivateQuietly(d.subaccountCode());
        return PayoutAdminReviewResponse.from(d.review());
    }

    // --- internals ---------------------------------------------------------

    @Transactional
    public PayoutAdminReview applyApproval(UUID adminUserId, UUID reviewId,
                                           ApproveReviewRequest body) {
        PayoutAdminReview review = loadOpenForUpdate(reviewId);
        RestaurantPayoutAccount account = accounts.findByIdForUpdate(review.getAccountId())
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND",
                        "The payout account for this review no longer exists"));
        if (account.getStatus() != PayoutAccountStatus.PENDING_ADMIN_REVIEW) {
            throw ApiException.conflict("ACCOUNT_NOT_UNDER_REVIEW",
                    "This account is not under admin review");
        }

        locks.ensureRow(account.getRestaurantId());
        locks.lock(account.getRestaurantId());

        Instant now = clock.instant();
        review.setStatus(PayoutAdminReviewStatus.APPROVED);
        review.setDecidedBy(adminUserId);
        review.setCallNote(body.callNote());
        review.setDecidedAt(now);
        reviews.save(review);

        // Admin OK after owner SMS-confirm: run the same activate-or-hold path.
        lifecycle.activateOrStartHold(account);
        return review;
    }

    @Transactional
    public Decision applyRejection(UUID adminUserId, UUID reviewId, RejectReviewRequest body) {
        PayoutAdminReview review = loadOpenForUpdate(reviewId);
        RestaurantPayoutAccount account = accounts.findByIdForUpdate(review.getAccountId())
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND",
                        "The payout account for this review no longer exists"));
        if (account.getStatus() != PayoutAccountStatus.PENDING_ADMIN_REVIEW) {
            throw ApiException.conflict("ACCOUNT_NOT_UNDER_REVIEW",
                    "This account is not under admin review");
        }

        Instant now = clock.instant();
        review.setStatus(PayoutAdminReviewStatus.REJECTED);
        review.setDecidedBy(adminUserId);
        review.setCallNote(body.reason());
        review.setDecidedAt(now);
        reviews.save(review);

        account.setStatus(PayoutAccountStatus.REJECTED);
        account.setUpdatedAt(now);
        accounts.save(account);

        outbox.write("notification-requested", "User", account.getOwnerUserId().toString(),
                new NotificationRequestedEvent(account.getOwnerUserId(), null,
                        PayoutLifecycleService.ALL_CHANNELS,
                        "PAYOUT_CHANGE_REJECTED",
                        Map.of("bankName", account.getBankName(),
                                "accountLast4", account.getAccountLast4(),
                                "reason", body.reason()),
                        now));
        return new Decision(review, account.getSubaccountCode());
    }

    private PayoutAdminReview loadOpenForUpdate(UUID reviewId) {
        PayoutAdminReview review = reviews.findByIdForUpdate(reviewId)
                .orElseThrow(() -> ApiException.notFound("REVIEW_NOT_FOUND",
                        "No payout review with that id"));
        if (review.getStatus() != PayoutAdminReviewStatus.OPEN) {
            throw ApiException.conflict("REVIEW_NOT_OPEN",
                    "This review has already been decided");
        }
        return review;
    }

    private void deactivateQuietly(String subaccountCode) {
        try {
            paystack.deactivateSubaccount(subaccountCode);
        } catch (Exception ex) {
            log.warn("Could not deactivate Paystack subaccount {} after admin reject: {}",
                    subaccountCode, ex.getMessage());
        }
    }

    public record Decision(PayoutAdminReview review, String subaccountCode) {}
}
