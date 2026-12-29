package com.mealmove.payment.service;

import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.Refund;
import com.mealmove.payment.model.RefundStatus;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.repository.RefundRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Drives a {@link Refund} row through its Paystack lifecycle. Every call to this class
 * runs OUTSIDE any DB transaction: the Paystack HTTP happens between short state-machine
 * transactions on {@link RefundService}.
 *
 * <h2>No-double-refund rule</h2>
 * <ul>
 *   <li>First attempt ({@code attempt_count == 0}) posts a new refund.</li>
 *   <li>Every retry lists Paystack's refunds for the transaction first, and - if one
 *       already matches - adopts it instead of posting again. Paystack's 4xx
 *       "already refunded" response takes the same adoption path.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundExecutor {

    private final RefundRepository refunds;
    private final PaymentAttemptRepository attempts;
    private final PaystackClient paystack;
    private final RefundService refundService;

    /**
     * Drives one refund row forward by one Paystack round.
     * <p>Returns the row in its new state (PROCESSING, PENDING with a scheduled retry, or
     * FAILED). Noop when the row is already terminal or {@code ON_HOLD}.
     */
    public Refund execute(UUID refundId) {
        Refund refund = refunds.findById(refundId)
                .orElseThrow(() -> ApiException.notFound("REFUND_NOT_FOUND",
                        "No refund with that id"));
        if (refund.getStatus() != RefundStatus.REFUND_PENDING) {
            log.debug("Refund {} is {}, not executing", refund.getId(), refund.getStatus());
            return refund;
        }

        String reference = resolveReference(refund);

        // On retries list first; if Paystack already holds a refund for this transaction,
        // adopt whichever matches the amount rather than POSTing again.
        if (refund.getAttemptCount() > 0) {
            Refund adopted = tryAdopt(refund, reference);
            if (adopted != null) return adopted;
        }

        PaystackClient.RefundOutcome outcome;
        try {
            outcome = paystack.refund(reference, refund.getAmountKobo());
        } catch (ApiException ex) {
            // 5xx / I/O becomes PAYMENT_PROVIDER_UNAVAILABLE; schedule a retry.
            if ("PAYMENT_PROVIDER_UNAVAILABLE".equals(ex.getCode())) {
                log.warn("Refund {} unavailable: {} - scheduling retry", refund.getId(), ex.getMessage());
                return refundService.scheduleRetry(refund.getId(),
                        "PAYSTACK_UNAVAILABLE", ex.getMessage());
            }
            // PAYSTACK_REFUND_REJECTED / any other 4xx that wasn't already-refunded: terminal.
            log.warn("Refund {} rejected: {} {}", refund.getId(), ex.getCode(), ex.getMessage());
            return refundService.markFailed(refund.getId(),
                    Objects.requireNonNullElse(ex.getCode(), "PAYSTACK_REJECTED"),
                    ex.getMessage());
        }

        return switch (outcome) {
            case PaystackClient.RefundOutcome.Created c ->
                    refundService.markProcessing(refund.getId(), c.paystackRefundId(), false);
            case PaystackClient.RefundOutcome.AlreadyRefunded ar -> {
                // Paystack says one already exists - list and adopt it. If the list is empty,
                // schedule a retry: the list endpoint is eventually-consistent, so a second
                // call a few seconds later often returns the newly-created refund. Only after
                // scheduleRetry exhausts MAX_ATTEMPTS does it flip the row to FAILED.
                Refund adopted = tryAdopt(refund, reference);
                if (adopted != null) yield adopted;
                log.warn("Refund {}: Paystack reported already-refunded ({}) but list is empty - scheduling retry",
                        refund.getId(), ar.code());
                yield refundService.scheduleRetry(refund.getId(),
                        "PAYSTACK_ALREADY_REFUNDED_NO_LIST",
                        "Paystack returned already-refunded but GET /refund listed nothing");
            }
        };
    }

    /**
     * Lists Paystack's refunds for the transaction and, if any match the amount we're
     * trying to refund, adopts it. Returns the updated row, or null if adoption didn't
     * fire (empty list or no amount match).
     */
    private Refund tryAdopt(Refund refund, String reference) {
        List<PaystackClient.RefundData> existing;
        try {
            existing = paystack.listRefunds(reference);
        } catch (ApiException ex) {
            if ("PAYMENT_PROVIDER_UNAVAILABLE".equals(ex.getCode())) {
                // Listing itself failed. Treat as a retry so we try again later - never
                // POST a second refund just because the list call hiccuped.
                refundService.scheduleRetry(refund.getId(),
                        "PAYSTACK_UNAVAILABLE_LIST", ex.getMessage());
                return refunds.findById(refund.getId()).orElse(refund);
            }
            throw ex;
        }
        PaystackClient.RefundData match = existing.stream()
                .filter(r -> r.amount() == refund.getAmountKobo())
                .findFirst()
                .orElse(null);
        if (match == null) return null;
        log.info("Refund {}: adopting existing Paystack refund id={} amount={}",
                refund.getId(), match.id(), match.amount());
        return refundService.markProcessing(refund.getId(), String.valueOf(match.id()), true);
    }

    private String resolveReference(Refund refund) {
        return attempts.findById(refund.getPaymentAttemptId())
                .orElseThrow(() -> ApiException.notFound("PAYMENT_NOT_FOUND",
                        "Payment attempt behind this refund is gone"))
                .getReference();
    }
}
