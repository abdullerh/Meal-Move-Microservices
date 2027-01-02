package com.mealmove.payment.service;

import com.mealmove.payment.model.RefundReason;
import com.mealmove.payment.model.VendorDebt;
import com.mealmove.payment.model.VendorDebtRecovery;
import com.mealmove.payment.model.VendorDebtRecoveryStatus;
import com.mealmove.payment.model.VendorDebtSpeedup;
import com.mealmove.payment.model.VendorDebtStatus;
import com.mealmove.payment.repository.VendorDebtRecoveryRepository;
import com.mealmove.payment.repository.VendorDebtRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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

    /**
     * Default 30/30/30/10 schedule a debt follows across the vendor's next four orders.
     * One entry per installment; after the last entry, the whole remaining outstanding
     * goes on the next order (so a vendor whose debt somehow outlasts four orders is
     * closed out on the fifth, not left dangling).
     */
    static final int[] DEFAULT_SCHEDULE_PERCENTS = {30, 30, 30, 10};

    private final VendorDebtRepository debts;
    private final VendorDebtRecoveryRepository recoveries;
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

    // ====================================================================
    // Step d - the reservation planner
    // ====================================================================

    /**
     * Picks which debts to pull slices from for an in-flight initialize, under a
     * per-restaurant lock that prevents two concurrent planners for the same vendor from
     * reserving the same slice twice. Reads only - no writes - so the caller can compute
     * the split from {@link PlanResult#totalDebtKobo()} and still bail if it wants (e.g.
     * on a concurrent-winner race). Must be called inside a transaction; the caller then
     * follows up with {@link #recordReservations} on the same transaction once the
     * attempt row exists.
     *
     * <h2>Slice formula</h2>
     * For each OPEN debt, oldest first, until {@code maxDebtThisOrder} is exhausted:
     * <ul>
     *   <li>available = outstanding - reserved;</li>
     *   <li>desired is driven by the debt's own {@code speedup}:
     *       {@link VendorDebtSpeedup#FULL} takes all of {@code available},
     *       {@link VendorDebtSpeedup#HALF} takes {@code ceil(available / 2)},
     *       default takes {@code round(originalKobo * percent[installmentIndex] / 100)} - once
     *       the default schedule is past its last slot, the remainder is swept;</li>
     *   <li>slice = min(desired, available, remainingCap).</li>
     * </ul>
     * {@code remainingCap} starts at {@code maxDebtThisOrder} (= orderTotal - platformShare - halfFee,
     * pre-computed by the caller using {@link SplitCalculator}'s own numbers) and tracks how
     * much recovery still fits before the vendor's share would go negative.
     */
    public PlanResult plan(UUID restaurantId, long maxDebtThisOrder) {
        // Assumes the caller already holds the per-restaurant lock (see PaymentService.
        // planAndReserveNewAttempt, which calls ensureRow + lock as its first action so
        // the primary-payout read also sees a consistent snapshot).
        if (maxDebtThisOrder <= 0) return PlanResult.empty();

        // Repository orders by created_at ASC (oldest debt first), which is what we want.
        List<VendorDebt> openDebts = debts.findLiveByRestaurant(restaurantId).stream()
                .filter(d -> d.getStatus() == VendorDebtStatus.OPEN)
                .toList();

        long remaining = maxDebtThisOrder;
        List<Slice> slices = new ArrayList<>();
        for (VendorDebt d : openDebts) {
            if (remaining <= 0) break;
            long available = d.getOutstandingKobo() - d.getReservedKobo();
            if (available <= 0) continue;
            long desired = desiredSlice(d);
            long slice = Math.min(Math.min(desired, available), remaining);
            if (slice <= 0) continue;
            slices.add(new Slice(d.getId(), slice));
            remaining -= slice;
        }
        long total = slices.stream().mapToLong(Slice::amountKobo).sum();
        return new PlanResult(slices, total);
    }

    /**
     * Writes the planned slices as RESERVED {@link VendorDebtRecovery} rows, locked
     * by {@link VendorDebtRepository#findByIdForUpdate(UUID)} on each debt, bumping
     * {@code reserved_kobo} and {@code installment_index}. Must run in the same
     * transaction as {@link #plan} so the per-restaurant lock serialises the whole thing.
     */
    @Transactional
    public void recordReservations(UUID paymentAttemptId, PlanResult plan) {
        if (plan.slices().isEmpty()) return;
        Instant now = clock.instant();
        for (Slice s : plan.slices()) {
            VendorDebt d = debts.findByIdForUpdate(s.debtId()).orElseThrow();
            d.setReservedKobo(d.getReservedKobo() + s.amountKobo());
            short newIndex = (short) (d.getInstallmentIndex() + 1);
            VendorDebtRecovery row = VendorDebtRecovery.builder()
                    .id(UUID.randomUUID())
                    .vendorDebtId(d.getId())
                    .paymentAttemptId(paymentAttemptId)
                    .amountKobo(s.amountKobo())
                    .installmentIndex(d.getInstallmentIndex())
                    .status(VendorDebtRecoveryStatus.RESERVED)
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
            d.setInstallmentIndex(newIndex);
            d.setUpdatedAt(now);
            debts.save(d);
            recoveries.save(row);
            log.info("Reserved {} kobo on debt {} (new installment={}) for attempt {}",
                    s.amountKobo(), d.getId(), newIndex, paymentAttemptId);
        }
    }

    /**
     * Release path: Paystack initialize failed, abandon lifted, or any other
     * "the attempt will never reach SUCCESS" outcome. Moves every RESERVED row on the
     * attempt to RELEASED, rewinds {@code reserved_kobo} and {@code installment_index}
     * on the matching debt. Assumes the caller already holds the per-restaurant lock.
     */
    @Transactional
    public void releaseReservations(UUID paymentAttemptId) {
        List<VendorDebtRecovery> live = recoveries.findLiveByAttempt(paymentAttemptId);
        Instant now = clock.instant();
        for (VendorDebtRecovery r : live) {
            if (r.getStatus() != VendorDebtRecoveryStatus.RESERVED) continue; // RECOVERED stays
            VendorDebt d = debts.findByIdForUpdate(r.getVendorDebtId()).orElseThrow();
            d.setReservedKobo(Math.max(0L, d.getReservedKobo() - r.getAmountKobo()));
            d.setInstallmentIndex((short) Math.max(0, d.getInstallmentIndex() - 1));
            d.setUpdatedAt(now);
            debts.save(d);
            r.setStatus(VendorDebtRecoveryStatus.RELEASED);
            r.setFinalizedAt(now);
            r.setUpdatedAt(now);
            recoveries.save(r);
            log.info("Released reservation of {} kobo on debt {} from attempt {}",
                    r.getAmountKobo(), d.getId(), paymentAttemptId);
        }
    }

    /**
     * Per-debt slice amount before the per-order cap is applied. FULL and HALF are both
     * driven by {@code originalKobo} (what the vendor notification promised) - the
     * available-minimum cap is applied by the caller. Example: with HALF and an original
     * debt of ₦4908.38, every order recovers exactly half of the original, ₦2454.19,
     * until the available remaining drops below that, which is then the sweep.
     */
    private static long desiredSlice(VendorDebt d) {
        VendorDebtSpeedup sp = d.getSpeedup();
        if (sp == VendorDebtSpeedup.FULL) return d.getOriginalKobo();
        if (sp == VendorDebtSpeedup.HALF) return halfUp(d.getOriginalKobo(), 50);

        int idx = d.getInstallmentIndex();
        if (idx >= DEFAULT_SCHEDULE_PERCENTS.length) return d.getOriginalKobo(); // past schedule - sweep
        int pct = DEFAULT_SCHEDULE_PERCENTS[idx];
        return halfUp(d.getOriginalKobo(), pct);
    }

    private static long halfUp(long kobo, int percent) {
        return BigDecimal.valueOf(kobo).multiply(BigDecimal.valueOf(percent))
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /** One slice the planner picked. Caller writes the matching recovery row. */
    public record Slice(UUID debtId, long amountKobo) {}

    /** Output of {@link #plan}. {@code totalDebtKobo} goes straight to {@link SplitCalculator}. */
    public record PlanResult(List<Slice> slices, long totalDebtKobo) {
        public static PlanResult empty() { return new PlanResult(List.of(), 0L); }
    }
}
