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

    private final PaymentAttemptRepository attempts;
    private final OrderServiceClient orderServiceClient;
    private final PaystackClient paystack;
    private final RestaurantPayoutAccountRepository payoutAccounts;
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

        // 4. Split lookup OUTSIDE any tx (short reads only, no HTTP). This runs before the
        // reserve so a restaurant with no ACTIVE primary gets 409 before we burn an attempt_no.
        SplitPayload split = computeSplit(order, amountKobo);

        ReservationOutcome outcome = self.reserveNewAttempt(
                orderId, callerId, amountKobo, now, order.paymentExpiresAt(), split);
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
                    split.subaccountCode(), split.transactionChargeKobo(), "account"));
        } catch (ApiException ex) {
            // Paystack is down: mark this attempt FAILED so a retry can allocate a new attempt_no.
            self.markReservationFailed(attempt.getId(), "PAYSTACK_INIT_FAILED", ex.getMessage());
            throw ex;
        }

        // 6. Short tx: patch the attempt with the Paystack response.
        return respond(self.saveInitializedAttempt(attempt.getId(),
                paystackResp.access_code(), paystackResp.authorization_url()));
    }

    /**
     * Looks up the restaurant's ACTIVE primary payout account, reads the current fee settings
     * and the vendor's outstanding debt, and asks {@link SplitCalculator} to compute the
     * numbers that go to Paystack. Called OUTSIDE any DB transaction.
     *
     * <p>A restaurant without an ACTIVE primary can't accept payments: throws 409
     * {@code RESTAURANT_PAYOUT_NOT_READY}. This mirrors the gate order-service enforces on
     * {@code createOrder} (step d), so by the time a customer gets here the window is very
     * small - but a payout account can be cancelled or removed in flight.
     */
    private SplitPayload computeSplit(OrderView order, long amountKobo) {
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
        long debt = vendorDebtService.getOutstandingDebtKobo(order.restaurantId());
        SplitCalculator.SplitResult r = splitCalculator.compute(amountKobo, platformShare, debt, fee);
        return new SplitPayload(primary.getSubaccountCode(),
                r.transactionChargeKobo(), r.estimatedFeeKobo(), r.carryOverKobo());
    }

    /** What the reserve tx needs to persist on the new payment_attempts row. */
    public record SplitPayload(String subaccountCode, long transactionChargeKobo,
                               long estimatedFeeKobo, long carryOverKobo) {}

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

    /**
     * Inserts a placeholder PENDING row with {@code (order_id, attempt_no)} and the computed
     * reference. If a concurrent initialize wins the race on the unique constraint we reload
     * and return the winner, marked via {@link ReservationOutcome#concurrentWinner()}.
     */
    @Transactional
    public ReservationOutcome reserveNewAttempt(UUID orderId, UUID customerId, long amountKobo,
                                                Instant now, Instant orderPaymentExpiresAt,
                                                SplitPayload split) {
        int nextAttemptNo = attempts.maxAttemptNoForOrder(orderId) + 1;
        String reference = "MM-" + orderId + "-" + nextAttemptNo;
        PaymentAttempt row = PaymentAttempt.builder()
                .id(UUID.randomUUID())
                .orderId(orderId)
                .customerId(customerId)
                .attemptNo(nextAttemptNo)
                .reference(reference)
                .amountKobo(amountKobo)
                .currency("NGN")
                .status(AttemptStatus.PENDING)
                .initializedAt(now)
                .orderPaymentExpiresAt(orderPaymentExpiresAt)
                .subaccountCode(split.subaccountCode())
                .transactionChargeKobo(split.transactionChargeKobo())
                .estimatedFeeKobo(split.estimatedFeeKobo())
                .carryOverKobo(split.carryOverKobo())
                .build();
        try {
            return new ReservationOutcome(attempts.save(row), false);
        } catch (DataIntegrityViolationException dup) {
            List<PaymentAttempt> winner = attempts.findLatestForOrder(orderId, PageRequest.of(0, 1));
            if (!winner.isEmpty()) {
                log.info("Lost initialize race for order {}; winner reference={} inFlight={}",
                        orderId, winner.get(0).getReference(), winner.get(0).getAuthorizationUrl() == null);
                return new ReservationOutcome(winner.get(0), true);
            }
            throw dup;
        }
    }

    /** Return value of {@link #reserveNewAttempt}. {@code concurrentWinner} is true when another request already inserted the winning row. */
    public record ReservationOutcome(PaymentAttempt row, boolean concurrentWinner) {}

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PaymentAttempt saveInitializedAttempt(UUID attemptId, String accessCode, String authorizationUrl) {
        PaymentAttempt a = attempts.findById(attemptId).orElseThrow();
        a.setAccessCode(accessCode);
        a.setAuthorizationUrl(authorizationUrl);
        return attempts.save(a);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markReservationFailed(UUID attemptId, String failureCode, String failureMessage) {
        attempts.findById(attemptId).ifPresent(a -> {
            a.setStatus(AttemptStatus.FAILED);
            a.setFailureCode(failureCode);
            a.setFailureMessage(failureMessage);
            a.setFinalizedAt(clock.instant());
            attempts.save(a);
        });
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
