package com.mealmove.payment.service;

import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.Refund;
import com.mealmove.payment.model.RefundReason;
import com.mealmove.payment.model.RefundStatus;
import com.mealmove.payment.repository.RefundRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Lifecycle for the Part 3 {@link Refund} row. Step a ships the state machine and backoff
 * schedule only - no Paystack HTTP calls, no vendor-debt creation. Step b wires the
 * Paystack refund + list-and-adopt + webhook handling onto this skeleton.
 *
 * <p>Transition rules:
 * <ul>
 *   <li>Every reason except {@link RefundReason#MISMATCH} starts in {@link RefundStatus#REFUND_PENDING}.
 *       Mismatches start in {@link RefundStatus#ON_HOLD}; payment-service never calls Paystack
 *       for these, and admins must act.</li>
 *   <li>Terminal states ({@code REFUNDED}, {@code FAILED}) are never left.</li>
 *   <li>{@link #scheduleRetry} increments {@code attempt_count} and, once it hits
 *       {@link #MAX_ATTEMPTS}, flips the row to {@code FAILED} in the same call instead of
 *       scheduling another retry.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundService {

    /** The retry cap called out in the plan: after five failed Paystack rounds, stop and alert. */
    static final short MAX_ATTEMPTS = 5;

    /**
     * Backoff schedule from the plan: 30s, 2m, 10m, 1h, 6h. One entry per executed attempt
     * (so {@code BACKOFF[0]} is the wait before attempt #2).
     */
    static final Duration[] BACKOFF = {
            Duration.ofSeconds(30),
            Duration.ofMinutes(2),
            Duration.ofMinutes(10),
            Duration.ofHours(1),
            Duration.ofHours(6),
    };

    private final RefundRepository refunds;
    private final VendorDebtLedger ledger;
    private final Clock clock;

    /**
     * Opens a new refund for a paid attempt in {@link RefundStatus#REFUND_PENDING}. Covers
     * every automatically-refundable case: the three cross-service reasons and the two
     * internal reasons - {@link RefundReason#DOUBLE_CHARGE} and {@link RefundReason#MISMATCH}
     * (the Part 1 verification-mismatch path refunds automatically; the caller passes the
     * Paystack-actual amount for a mismatch, not the attempt's expected amount).
     * <p>
     * Fails with {@code REFUND_ALREADY_EXISTS} if a row already exists for the attempt;
     * whole-order refunds only.
     */
    @Transactional
    public Refund open(UUID paymentAttemptId, long amountKobo, RefundReason reason) {
        refunds.findByPaymentAttemptId(paymentAttemptId).ifPresent(existing -> {
            throw ApiException.conflict("REFUND_ALREADY_EXISTS",
                    "A refund already exists for this payment attempt");
        });
        Instant now = clock.instant();
        Refund r = Refund.builder()
                .id(UUID.randomUUID())
                .paymentAttemptId(paymentAttemptId)
                .amountKobo(amountKobo)
                .reason(reason)
                .status(RefundStatus.REFUND_PENDING)
                .adopted(false)
                .attemptCount((short) 0)
                .nextRetryAt(now)
                .createdAt(now)
                .updatedAt(now)
                .build();
        return refunds.save(r);
    }

    /**
     * Opens a refund in {@link RefundStatus#ON_HOLD}: payment-service will never call
     * Paystack for this row and will never create a vendor debt. Used when a
     * {@code refund-requested} event's reason and feeBearer don't cross-check, so the
     * event's content isn't trusted. The row still names the attempt it's for (the order's
     * SUCCESS attempt, resolved by the caller) so admins can see what's stuck. The caller
     * also raises the SUPERADMIN + FINANCE alert and stamps {@code last_alerted_at} via
     * {@link #markAlerted}; the 24h re-alert is driven by the backup scan.
     */
    @Transactional
    public Refund openOnHold(UUID paymentAttemptId, long amountKobo, RefundReason reason,
                             String failureCode, String failureMessage) {
        refunds.findByPaymentAttemptId(paymentAttemptId).ifPresent(existing -> {
            throw ApiException.conflict("REFUND_ALREADY_EXISTS",
                    "A refund already exists for this payment attempt");
        });
        Instant now = clock.instant();
        Refund r = Refund.builder()
                .id(UUID.randomUUID())
                .paymentAttemptId(paymentAttemptId)
                .amountKobo(amountKobo)
                .reason(reason)
                .status(RefundStatus.ON_HOLD)
                .adopted(false)
                .attemptCount((short) 0)
                .nextRetryAt(null)
                .failureCode(failureCode)
                .failureMessage(failureMessage)
                .createdAt(now)
                .updatedAt(now)
                .build();
        return refunds.save(r);
    }

    /** PENDING -> PROCESSING. Paystack accepted the refund (fresh or adopted). */
    @Transactional
    public Refund markProcessing(UUID refundId, String paystackRefundId, boolean adopted) {
        Refund r = lockOrThrow(refundId);
        requireFromNonTerminal(r, "markProcessing");
        if (r.getStatus() != RefundStatus.REFUND_PENDING) {
            throw new IllegalStateException("markProcessing requires REFUND_PENDING, was " + r.getStatus());
        }
        r.setStatus(RefundStatus.REFUND_PROCESSING);
        r.setPaystackRefundId(Objects.requireNonNull(paystackRefundId, "paystackRefundId"));
        r.setAdopted(r.isAdopted() || adopted);
        r.setNextRetryAt(null);
        r.setFailureCode(null);
        r.setFailureMessage(null);
        r.setUpdatedAt(clock.instant());
        return refunds.save(r);
    }

    /**
     * Terminal success. Flips any AWAITING_REFUND debt created for this refund to OPEN so
     * recovery can begin on the vendor's next order, and reverses any RECOVERED rows on
     * the refunded attempt - the customer has been paid back, the recovery must be undone.
     * Both debt changes happen under the per-restaurant lock held by
     * {@link VendorDebtLedger#onRefundSucceeded}.
     */
    @Transactional
    public Refund markRefunded(UUID refundId) {
        Refund r = lockOrThrow(refundId);
        requireFromNonTerminal(r, "markRefunded");
        Instant now = clock.instant();
        r.setStatus(RefundStatus.REFUNDED);
        r.setNextRetryAt(null);
        r.setFailureCode(null);
        r.setFailureMessage(null);
        r.setUpdatedAt(now);
        r.setFinalizedAt(now);
        Refund saved = refunds.save(r);
        ledger.onRefundSucceeded(refundId, saved.getPaymentAttemptId());
        return saved;
    }

    /**
     * Terminal failure. Caller is responsible for alerting SUPERADMIN + FINANCE. Any debt
     * attached to this refund is CANCELLED under the per-restaurant lock - the customer
     * was never paid, so Meal Move has nothing to recover.
     */
    @Transactional
    public Refund markFailed(UUID refundId, String failureCode, String failureMessage) {
        Refund r = lockOrThrow(refundId);
        requireFromNonTerminal(r, "markFailed");
        Instant now = clock.instant();
        r.setStatus(RefundStatus.FAILED);
        r.setFailureCode(failureCode);
        r.setFailureMessage(failureMessage);
        r.setNextRetryAt(null);
        r.setUpdatedAt(now);
        r.setFinalizedAt(now);
        Refund saved = refunds.save(r);
        ledger.onRefundFailed(refundId, saved.getPaymentAttemptId());
        return saved;
    }

    /**
     * Records a 5xx / I/O outcome: bumps {@code attempt_count}, schedules the next retry per
     * {@link #BACKOFF}, and - once {@code attempt_count} has consumed every slot - flips the
     * row to FAILED instead of scheduling again. Returns the row either way.
     */
    @Transactional
    public Refund scheduleRetry(UUID refundId, String failureCode, String failureMessage) {
        Refund r = lockOrThrow(refundId);
        requireFromNonTerminal(r, "scheduleRetry");
        if (r.getStatus() != RefundStatus.REFUND_PENDING) {
            // PROCESSING retries aren't a thing; webhooks drive terminal transitions from there.
            throw new IllegalStateException("scheduleRetry requires REFUND_PENDING, was " + r.getStatus());
        }
        Instant now = clock.instant();
        short next = (short) (r.getAttemptCount() + 1);
        if (next >= MAX_ATTEMPTS) {
            r.setAttemptCount(next);
            r.setStatus(RefundStatus.FAILED);
            r.setFailureCode(failureCode);
            r.setFailureMessage(failureMessage);
            r.setNextRetryAt(null);
            r.setUpdatedAt(now);
            r.setFinalizedAt(now);
            log.warn("Refund {} exhausted {} attempts: code={}", r.getId(), MAX_ATTEMPTS, failureCode);
            return refunds.save(r);
        }
        r.setAttemptCount(next);
        r.setFailureCode(failureCode);
        r.setFailureMessage(failureMessage);
        r.setNextRetryAt(now.plus(BACKOFF[next - 1]));
        r.setUpdatedAt(now);
        return refunds.save(r);
    }

    /** Records that the SUPERADMIN+FINANCE alert has just fired. Used by the 24h ON_HOLD re-alert. */
    @Transactional
    public Refund markAlerted(UUID refundId) {
        Refund r = lockOrThrow(refundId);
        r.setLastAlertedAt(clock.instant());
        r.setUpdatedAt(r.getLastAlertedAt());
        return refunds.save(r);
    }

    @Transactional(readOnly = true)
    public List<Refund> dueForRetry() {
        return refunds.findPendingDue(RefundStatus.REFUND_PENDING, clock.instant());
    }

    @Transactional(readOnly = true)
    public List<Refund> onHoldDueForRealert(Duration quietPeriod) {
        return refunds.findOnHoldNeedingAlert(clock.instant().minus(quietPeriod));
    }

    private Refund lockOrThrow(UUID refundId) {
        return refunds.findByIdForUpdate(refundId)
                .orElseThrow(() -> ApiException.notFound("REFUND_NOT_FOUND",
                        "No refund with that id"));
    }

    private static void requireFromNonTerminal(Refund r, String op) {
        if (r.getStatus().isTerminal()) {
            throw new IllegalStateException(op + " refused: refund " + r.getId()
                    + " is already " + r.getStatus());
        }
    }
}
