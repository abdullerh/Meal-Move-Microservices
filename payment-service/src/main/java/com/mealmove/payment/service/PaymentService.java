package com.mealmove.payment.service;

import com.mealmove.payment.config.PaymentProperties;
import com.mealmove.payment.dto.InitializePaymentResponse;
import com.mealmove.payment.dto.PaymentStatusResponse;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.AttemptStatus;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.PaymentFeeSettings;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.repository.RestaurantPayoutLockRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Payment-flow orchestrator.
 *
 * <p>No HTTP ever runs inside a DB transaction. The flow is read-order (HTTP) &rarr;
 * reserve-attempt-row (short tx) &rarr; call-Paystack (HTTP) &rarr; patch-attempt-row
 * (short tx). The reserve step uses the {@code (order_id, attempt_no)} unique constraint
 * to resolve concurrent initialize calls: the loser catches the integrity violation and
 * re-reads to return the winner's row.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    /**
     * Minimum kobo the vendor's share must retain on any one order. Paystack may reject a
     * split whose subaccount share is zero (unconfirmed; to be checked in the step i live
     * run). 100 kobo keeps the vendor's share above zero.
     */
    static final long MIN_VENDOR_SHARE_KOBO = 100L;

    private final PaymentAttemptRepository attempts;
    private final OrderServiceClient orderServiceClient;
    private final PaystackClient paystack;
    private final RestaurantPayoutAccountRepository payoutAccounts;
    private final RestaurantPayoutLockRepository restaurantLocks;
    private final FeeSettingsService feeSettingsService;
    private final SplitCalculator splitCalculator;
    private final VendorDebtService vendorDebtService;
    private final PaymentProperties properties;
    private final Clock clock;
    /** Self-proxy so @Transactional on the helper methods below actually fires. */
    @Autowired @Lazy private PaymentService self;

    public InitializePaymentResponse initialize(UUID orderId, UUID callerId, String callerEmail, String bearer) {
        // 1. HTTP outside tx: pull the order (order-service enforces ownership).
        OrderView order = orderServiceClient.fetchOrder(orderId, bearer);

        // 2. Validate - pure logic, no DB and no HTTP.
        if (!orderId.equals(order.id()) || !callerId.equals(order.customerId())) {
            throw ApiException.forbidden("ORDER_NOT_YOURS", "This order belongs to another customer");
        }
        if (!"AWAITING_PAYMENT".equals(order.status())) {
            throw ApiException.conflict("ORDER_NOT_PAYABLE",
                    "Order is " + order.status() + "; only AWAITING_PAYMENT orders can be paid");
        }
        if (order.paymentExpiresAt() == null) {
            throw ApiException.conflict("ORDER_WITHOUT_PAYMENT_WINDOW",
                    "Order has no payment window set");
        }
        Instant now = clock.instant();
        Instant cutoff = order.paymentExpiresAt().minus(properties.windowClosingGrace());
        if (!now.isBefore(cutoff)) {
            throw ApiException.conflict("PAYMENT_WINDOW_CLOSING", "Please place your order again");
        }
        long amountKobo = toKoboExact(order.total());

        // 3. Short tx: reuse a fresh PENDING attempt if there is one, otherwise reserve a new row.
        // Reuse is limited to attempts where amount_kobo matches the order's current total -
        // the order could have changed (price edit, promo update) since the first initialize.
        // Reuse skips the split lookup; the attempt already carries subaccount + charge.
        PaymentAttempt reused = self.reusePendingIfFresh(orderId, amountKobo, now);
        if (reused != null) {
            log.info("Reusing PENDING attempt {} for order {} (initialized {}s ago)",
                    reused.getReference(), orderId,
                    (now.toEpochMilli() - reused.getInitializedAt().toEpochMilli()) / 1000);
            return respond(reused);
        }

        // 4. One tx holding the per-restaurant lock: plan debt reservations, compute split,
        // insert the attempt, write the RESERVED recovery rows. Doing this together means
        // two concurrent initializes for the same restaurant can never plan the same slice.
        // A (order_id, attempt_no) race raises DataIntegrityViolationException on commit;
        // we catch it here so the reload runs in a FRESH read (Postgres aborts the first tx,
        // which would make the reload inside the @Transactional method fail).
        ReservationOutcome outcome;
        try {
            outcome = self.planAndReserveNewAttempt(order, callerId, amountKobo, now);
        } catch (DataIntegrityViolationException dup) {
            PaymentAttempt winner = attempts.findLatestForOrder(order.id(), PageRequest.of(0, 1))
                    .stream().findFirst().orElseThrow(() -> dup);
            log.info("Lost initialize race for order {}; winner reference={} inFlight={}",
                    order.id(), winner.getReference(), winner.getAuthorizationUrl() == null);
            outcome = new ReservationOutcome(winner, true);
        }
        PaymentAttempt attempt = outcome.row();
        if (outcome.concurrentWinner()) {
            if (attempt.getAuthorizationUrl() != null) {
                // Concurrent winner has already finished Paystack initialize - safe to hand it back.
                return respond(attempt);
            }
            // Winner is still mid-flight. We MUST NOT call Paystack initialize again with
            // the same reference; tell the client to try again in a moment.
            throw ApiException.conflict("PAYMENT_IN_PROGRESS",
                    "A payment attempt for this order is still being set up. Please try again shortly.");
        }

        // 5. HTTP outside tx: Paystack initialize, with the split.
        PaystackClient.InitializeResponse paystackResp;
        try {
            paystackResp = paystack.initialize(new PaystackClient.InitializeRequest(
                    callerEmail, amountKobo, attempt.getReference(), "NGN",
                    List.of("card", "bank", "bank_transfer", "ussd"),
                    Map.of("orderId", orderId.toString()),
                    attempt.getSubaccountCode(),
                    attempt.getTransactionChargeKobo() == null ? 0L : attempt.getTransactionChargeKobo(),
                    "account"));
        } catch (ApiException ex) {
            // Paystack is down: release the reservations we made (rewinds reserved_kobo and
            // installment_index) and mark the attempt FAILED so a retry can allocate a new
            // attempt_no on the vendor's next try.
            self.releaseReservationsAndFailAttempt(
                    attempt.getId(), order.restaurantId(), "PAYSTACK_INIT_FAILED", ex.getMessage());
            throw ex;
        }

        // 6. Short tx: patch the attempt with the Paystack response.
        return respond(self.saveInitializedAttempt(attempt.getId(),
                paystackResp.access_code(), paystackResp.authorization_url()));
    }

    /**
     * One transaction: hold the per-restaurant lock, plan which debt slices to recover on
     * this order, compute the split, insert the attempt row, and write the matching
     * RESERVED recovery rows. The lock is released only at commit, so two concurrent
     * initializes for the same restaurant see each other's reserved_kobo and cannot plan
     * the same slice twice.
     *
     * <p>A restaurant without an ACTIVE primary gets 409 {@code RESTAURANT_PAYOUT_NOT_READY}
     * here, before we burn an attempt_no. order-service already gates createOrder on the
     * same signal, so this fires only when a payout account is cancelled mid-flight.
     */
    @Transactional
    public ReservationOutcome planAndReserveNewAttempt(OrderView order, UUID customerId,
                                                        long amountKobo, Instant now) {
        // Hold the per-restaurant lock FIRST so every read below (primary payout account,
        // debts, latest attempt) sees the serialised snapshot.
        restaurantLocks.ensureRow(order.restaurantId());
        restaurantLocks.lock(order.restaurantId());

        // Post-lock PENDING re-check: a second initialize for the same order that queued
        // behind the lock must not plan a fresh slice. If the winner's row is still a
        // reusable PENDING, hand it back as the concurrent winner. Same rule as the
        // pre-lock reuse check; this guards the window between that read and the lock.
        PaymentAttempt alive = livePendingAttemptForOrder(order.id(), amountKobo, now);
        if (alive != null) {
            return new ReservationOutcome(alive, true);
        }

        RestaurantPayoutAccount primary = payoutAccounts
                .findByRestaurantIdAndStatusAndPrimaryTrue(order.restaurantId(),
                        PayoutAccountStatus.ACTIVE)
                .orElseThrow(() -> ApiException.conflict("RESTAURANT_PAYOUT_NOT_READY",
                        "This restaurant does not have an active payout account set up"));
        long platformShare = toKoboExact(order.deliveryFee())
                - toKoboExact(order.deliveryFeeDiscount())
                + toKoboExact(order.serviceFee());
        if (platformShare < 0) {
            // order-service should never produce a discount larger than the delivery fee.
            throw ApiException.conflict("ORDER_FEES_NEGATIVE",
                    "Order-service returned a negative platform share for order " + order.id());
        }
        PaymentFeeSettings fee = feeSettingsService.loadCurrent();

        // Max debt this order can carry while keeping the vendor's share at or above
        // MIN_VENDOR_SHARE_KOBO. Paystack may reject a split whose subaccount share is
        // zero (unconfirmed; to be checked in the step i live run), so we keep the
        // vendor above zero. SplitCalculator still clamps as a safety net via carry_over.
        long halfFee = splitCalculator.estimatePaystackFee(amountKobo, fee) / 2;
        long maxDebtThisOrder = Math.max(0L,
                amountKobo - platformShare - halfFee - MIN_VENDOR_SHARE_KOBO);

        VendorDebtService.PlanResult plan = vendorDebtService.plan(order.restaurantId(), maxDebtThisOrder);

        SplitCalculator.SplitResult r = splitCalculator.compute(
                amountKobo, platformShare, plan.totalDebtKobo(), fee);

        int nextAttemptNo = attempts.maxAttemptNoForOrder(order.id()) + 1;
        String reference = "MM-" + order.id() + "-" + nextAttemptNo;
        PaymentAttempt row = PaymentAttempt.builder()
                .id(UUID.randomUUID())
                .orderId(order.id())
                .customerId(customerId)
                .attemptNo(nextAttemptNo)
                .reference(reference)
                .amountKobo(amountKobo)
                .currency("NGN")
                .status(AttemptStatus.PENDING)
                .initializedAt(now)
                .orderPaymentExpiresAt(order.paymentExpiresAt())
                .subaccountCode(primary.getSubaccountCode())
                .transactionChargeKobo(r.transactionChargeKobo())
                .estimatedFeeKobo(r.estimatedFeeKobo())
                .carryOverKobo(r.carryOverKobo())
                .build();
        // No in-tx DIVE catch: Postgres aborts the tx on a unique-constraint violation, so
        // a reload inside this method would fail. The caller catches DIVE and reloads the
        // winner in a fresh read.
        PaymentAttempt saved = attempts.saveAndFlush(row);
        vendorDebtService.recordReservations(saved.getId(), plan);
        return new ReservationOutcome(saved, false);
    }

    /**
     * Shared check used by {@link #reusePendingIfFresh} (pre-lock fast path) and by
     * {@link #planAndReserveNewAttempt} (post-lock barrier). Returns the latest attempt
     * when it is still a reusable PENDING against the current amount; null otherwise.
     */
    private PaymentAttempt livePendingAttemptForOrder(UUID orderId, long currentAmountKobo, Instant now) {
        List<PaymentAttempt> latest = attempts.findLatestForOrder(orderId, PageRequest.of(0, 1));
        if (latest.isEmpty()) return null;
        PaymentAttempt last = latest.get(0);
        if (last.getStatus() != AttemptStatus.PENDING) return null;
        if (last.getAmountKobo() != currentAmountKobo) return null;
        Instant reuseCutoff = last.getInitializedAt().plus(properties.pendingReuseWindow());
        if (now.isAfter(reuseCutoff)) return null;
        return last;
    }

    public PaymentStatusResponse readOwnStatus(String reference, UUID callerId) {
        PaymentAttempt attempt = attempts.findByReference(reference)
                .filter(a -> a.getCustomerId().equals(callerId))
                .orElseThrow(() -> ApiException.notFound("PAYMENT_NOT_FOUND",
                        "Payment attempt not found or not yours"));
        // Verification path lives in WebhookService to keep the webhook and the status endpoint
        // on the same code path. Part 1 wiring for that is in PaymentStatusController.
        return toStatusDto(attempt);
    }

    public PaymentStatusResponse toStatusDto(PaymentAttempt a) {
        return new PaymentStatusResponse(a.getId(), a.getReference(), a.getStatus(),
                a.getAmountKobo(), a.getPaystackFeeKobo(), a.getFinalizedAt(), a.getFailureCode());
    }

    // --- short-tx helpers (no HTTP inside any of these) ---

    @Transactional
    public PaymentAttempt reusePendingIfFresh(UUID orderId, long currentAmountKobo, Instant now) {
        List<PaymentAttempt> latest = attempts.findLatestForOrder(orderId, PageRequest.of(0, 1));
        if (latest.isEmpty()) return null;
        PaymentAttempt last = latest.get(0);
        if (last.getStatus() != AttemptStatus.PENDING) return null;
        if (last.getAmountKobo() != currentAmountKobo) return null; // order total changed
        Instant reuseCutoff = last.getInitializedAt().plus(properties.pendingReuseWindow());
        if (now.isAfter(reuseCutoff)) return null;
        if (last.getAuthorizationUrl() == null) return null; // another request is still mid-flight
        return last;
    }

    /** Return value of {@link #planAndReserveNewAttempt}. {@code concurrentWinner} is true when another request already inserted the winning row. */
    public record ReservationOutcome(PaymentAttempt row, boolean concurrentWinner) {}

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PaymentAttempt saveInitializedAttempt(UUID attemptId, String accessCode, String authorizationUrl) {
        PaymentAttempt a = attempts.findById(attemptId).orElseThrow();
        a.setAccessCode(accessCode);
        a.setAuthorizationUrl(authorizationUrl);
        return attempts.save(a);
    }

    /**
     * Paystack initialize failed - release any debt slices we reserved for this attempt,
     * rewind the matching debt counters, and mark the attempt FAILED so the next
     * initialize allocates a fresh attempt_no. REQUIRES_NEW keeps the release independent
     * of any outer tx that was poisoned by the initialize exception.
     *
     * <p>Lock order: attempt row FOR UPDATE → restaurant lock → debt rows. The attempt row
     * already exists (planAndReserveNewAttempt inserted it before the Paystack call), so we
     * take it first, matching the service-wide rule. {@link #planAndReserveNewAttempt} is
     * the single exception that takes the restaurant lock first, because the attempt row it
     * would lock doesn't exist yet.
     *
     * <p>Only a still-PENDING attempt is flipped to FAILED: if a late webhook raced us here
     * and already marked the row terminal, we don't clobber its outcome.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void releaseReservationsAndFailAttempt(UUID attemptId, UUID restaurantId,
                                                   String failureCode, String failureMessage) {
        PaymentAttempt attempt = attempts.findByIdForUpdate(attemptId).orElse(null);
        if (attempt == null) {
            log.warn("releaseReservationsAndFailAttempt: no attempt {} - nothing to do", attemptId);
            return;
        }
        if (attempt.getStatus() != AttemptStatus.PENDING) {
            log.info("releaseReservationsAndFailAttempt: attempt {} is already {} - leaving it",
                    attemptId, attempt.getStatus());
            return;
        }
        restaurantLocks.ensureRow(restaurantId);
        restaurantLocks.lock(restaurantId);
        vendorDebtService.releaseReservations(attemptId);
        attempt.setStatus(AttemptStatus.FAILED);
        attempt.setFailureCode(failureCode);
        attempt.setFailureMessage(failureMessage);
        attempt.setFinalizedAt(clock.instant());
        attempts.save(attempt);
    }

    private InitializePaymentResponse respond(PaymentAttempt a) {
        return new InitializePaymentResponse(a.getId(), a.getReference(),
                a.getAuthorizationUrl(), a.getAccessCode(), a.getAmountKobo());
    }

    /**
     * Converts the order's naira total to a whole number of kobo. Non-integer kobo is a bug
     * on the order side (zones + fees shouldn't produce fractional kobo), so we fail loudly
     * rather than silently round.
     */
    static long toKoboExact(BigDecimal naira) {
        if (naira == null) {
            throw new IllegalStateException("Order total is null");
        }
        BigDecimal kobo = naira.multiply(BigDecimal.valueOf(100));
        BigDecimal stripped = kobo.stripTrailingZeros();
        if (stripped.scale() > 0) {
            throw new IllegalStateException("Order total " + naira + " does not convert to whole kobo");
        }
        return kobo.longValueExact();
    }

    /** Package-private: exposed for tests, and so {@link WebhookService} can share the same lookup. */
    Optional<PaymentAttempt> findByReference(String reference) {
        return attempts.findByReference(reference);
    }
}
