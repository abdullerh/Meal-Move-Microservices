package com.mealmove.payment.service;

import com.mealmove.payment.model.RefundReason;
import com.mealmove.payment.model.VendorDebt;
import com.mealmove.payment.model.VendorDebtStatus;
import com.mealmove.payment.repository.VendorDebtRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Vendor-debt ledger. Entries are created at {@code refund-requested} time in
 * {@link VendorDebtStatus#AWAITING_REFUND} and flipped by the refund outcome:
 * {@link VendorDebtStatus#OPEN} once the refund is REFUNDED (recovery can begin),
 * {@link VendorDebtStatus#CANCELLED} if the refund ends FAILED.
 *
 * <p>Recovery itself (planner at initialize, applied amount on success) ships in
 * steps d + e; step c leaves outstanding_kobo untouched after creation.
 *
 * <p>The repository method {@link VendorDebtRepository#sumOutstanding(UUID)} backs the
 * split calculator's "how much does this vendor owe" read - only OPEN debts are counted,
 * AWAITING_REFUND is excluded on purpose so a refund that hasn't paid out yet never
 * drains an in-flight order.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VendorDebtService {

    private final VendorDebtRepository debts;
    private final Clock clock;

    /**
     * Records a new debt in AWAITING_REFUND. The caller supplies the refund id, so a
     * replay of the originating {@code refund-requested} event is rejected by the unique
     * constraint on (refund_id) - which is how the listener achieves idempotency.
     * Returns the new or existing row; the "already exists" branch is treated as a replay
     * no-op.
     */
    @Transactional
    public VendorDebt recordAwaitingRefund(UUID restaurantId, UUID orderId, UUID refundId,
                                            long amountKobo, RefundReason reason) {
        if (!reason.createsVendorDebt()) {
            throw new IllegalArgumentException("Reason " + reason + " does not create vendor debt");
        }
        return debts.findByRefundId(refundId).orElseGet(() -> {
            Instant now = clock.instant();
            VendorDebt debt = VendorDebt.builder()
                    .id(UUID.randomUUID())
                    .restaurantId(restaurantId)
                    .orderId(orderId)
                    .refundId(refundId)
                    .originalKobo(amountKobo)
                    .outstandingKobo(amountKobo)
                    .reservedKobo(0L)
                    .installmentIndex((short) 0)
                    .status(VendorDebtStatus.AWAITING_REFUND)
                    .reason(reason)
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
            log.info("Vendor debt {} opened AWAITING_REFUND for restaurant={} order={} refund={} amount={}",
                    debt.getId(), restaurantId, orderId, refundId, amountKobo);
            return debts.save(debt);
        });
    }

    /** AWAITING_REFUND -> OPEN. Called when the refund reaches REFUNDED. */
    @Transactional
    public void activateOnRefundSucceeded(UUID refundId) {
        VendorDebt debt = debts.findByRefundId(refundId).orElse(null);
        if (debt == null) return; // reasons like DOUBLE_CHARGE never create a debt
        if (debt.getStatus() == VendorDebtStatus.OPEN
                || debt.getStatus().isTerminal()) return;
        if (debt.getStatus() != VendorDebtStatus.AWAITING_REFUND) {
            throw new IllegalStateException("Cannot activate debt from " + debt.getStatus());
        }
        debt.setStatus(VendorDebtStatus.OPEN);
        debt.setUpdatedAt(clock.instant());
        debts.save(debt);
        log.info("Vendor debt {} is now OPEN; recovery begins on the next order", debt.getId());
    }

    /** AWAITING_REFUND -> CANCELLED. Called when the refund ends FAILED (the customer was never paid). */
    @Transactional
    public void cancelOnRefundFailed(UUID refundId) {
        VendorDebt debt = debts.findByRefundId(refundId).orElse(null);
        if (debt == null) return;
        if (debt.getStatus().isTerminal()) return;
        Instant now = clock.instant();
        debt.setStatus(VendorDebtStatus.CANCELLED);
        debt.setOutstandingKobo(0L);
        debt.setUpdatedAt(now);
        debt.setFinalizedAt(now);
        debts.save(debt);
        log.warn("Vendor debt {} CANCELLED because refund {} failed - alert SUPERADMIN+FINANCE",
                debt.getId(), refundId);
    }

    /**
     * How much the restaurant owes toward the current order. Deliberately pinned to {@code 0}
     * in step c: the real calculation needs the reservation planner that lands in step d
     * (per-order cap + 30/30/30/10 schedule, under a per-restaurant lock, with
     * vendor_debt_recoveries rows written in the same tx as the attempt). If we returned
     * the raw sum here, the next order would silently deduct the entire outstanding debt
     * with no recovery record, overbilling the vendor and leaving the ledger unable to
     * track progress.
     *
     * <p>The sum-of-outstanding read lives on {@link VendorDebtRepository#sumOutstanding(UUID)}
     * for the planner to call when it lands.
     */
    public long getOutstandingDebtKobo(UUID restaurantId) {
        return 0L;
    }
}
