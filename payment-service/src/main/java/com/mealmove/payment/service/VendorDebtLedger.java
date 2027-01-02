package com.mealmove.payment.service;

import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.model.VendorDebt;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.repository.RestaurantPayoutLockRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Transitions the vendor-debt ledger in step with an attempt or a refund's lifecycle.
 * Every public method resolves the attempt's restaurant, takes
 * {@code restaurant_payout_locks} for that restaurant, and only then hands off to
 * {@link VendorDebtService}. All state changes on debts and recoveries pass through here,
 * so the per-restaurant lock is held whenever any debt row is touched.
 *
 * <p>The attempt → restaurant lookup goes through {@code subaccount_code} (the attempt
 * carries it, populated at initialize time) rather than adding a column on
 * {@code payment_attempts}. The subaccount column is uniquely indexed (V11) so one
 * subaccount maps to exactly one payout account, and the payout account carries the
 * restaurant id.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VendorDebtLedger {

    private static final Set<String> ADMIN_AUDIENCE = Set.of("SUPERADMIN", "FINANCE");
    private static final Set<String> ADMIN_CHANNELS = Set.of("IN_APP", "EMAIL");

    private final VendorDebtService vendorDebts;
    private final PaymentAttemptRepository attempts;
    private final RestaurantPayoutAccountRepository payoutAccounts;
    private final RestaurantPayoutLockRepository restaurantLocks;
    private final OutboxWriter outbox;
    private final Clock clock;

    /**
     * Attempt finished in a state where Meal Move has the money (SUCCESS or
     * PAID_NEEDS_REFUND). Recover RESERVED rows, and also RELEASED rows for late
     * successes that came in after an earlier ABANDONED/FAILED.
     */
    @Transactional
    public void onAttemptSucceeded(UUID paymentAttemptId) {
        UUID restaurantId = resolveRestaurantId(paymentAttemptId);
        if (restaurantId == null) return;
        restaurantLocks.ensureRow(restaurantId);
        restaurantLocks.lock(restaurantId);
        vendorDebts.recoverForAttempt(paymentAttemptId, this::alertOverRecovery);
    }

    /**
     * Attempt finished in a non-recovering terminal state (ABANDONED, FAILED). The
     * RESERVED rows are returned to the ledger. PAID_NEEDS_REFUND must NOT come through
     * here - it counts as success; {@link #onAttemptSucceeded} recovers, and the refund
     * that follows reverses.
     */
    @Transactional
    public void onAttemptTerminalNoRecovery(UUID paymentAttemptId) {
        UUID restaurantId = resolveRestaurantId(paymentAttemptId);
        if (restaurantId == null) return;
        restaurantLocks.ensureRow(restaurantId);
        restaurantLocks.lock(restaurantId);
        vendorDebts.releaseReservations(paymentAttemptId);
    }

    /**
     * Refund reached REFUNDED. Flips any AWAITING_REFUND debt for this refund to OPEN so
     * recovery can begin, and reverses any RECOVERED rows on the refunded attempt (the
     * money has been returned to the customer). A CLOSED debt with reversed rows comes
     * back to OPEN.
     */
    @Transactional
    public void onRefundSucceeded(UUID refundId, UUID paymentAttemptId) {
        UUID restaurantId = resolveRestaurantId(paymentAttemptId);
        if (restaurantId == null) {
            // No payout account means there is no debt to activate either; both branches
            // would silently no-op. Safe to return.
            return;
        }
        restaurantLocks.ensureRow(restaurantId);
        restaurantLocks.lock(restaurantId);
        vendorDebts.activateOnRefundSucceeded(refundId);
        vendorDebts.reverseRecoveries(paymentAttemptId);
    }

    /**
     * Refund reached FAILED (terminal). Cancels the AWAITING_REFUND debt - Meal Move
     * never paid the customer back, so the vendor owes nothing. Recovery rows on the
     * attempt are untouched (the original payment still went through).
     */
    @Transactional
    public void onRefundFailed(UUID refundId, UUID paymentAttemptId) {
        UUID restaurantId = resolveRestaurantId(paymentAttemptId);
        if (restaurantId == null) return;
        restaurantLocks.ensureRow(restaurantId);
        restaurantLocks.lock(restaurantId);
        vendorDebts.cancelOnRefundFailed(refundId);
    }

    private UUID resolveRestaurantId(UUID paymentAttemptId) {
        PaymentAttempt attempt = attempts.findById(paymentAttemptId).orElse(null);
        if (attempt == null) {
            log.warn("VendorDebtLedger: no payment attempt {}", paymentAttemptId);
            return null;
        }
        String subaccount = attempt.getSubaccountCode();
        if (subaccount == null) {
            // Attempts before step d never had one; nothing to do on the ledger.
            return null;
        }
        return payoutAccounts.findFirstBySubaccountCodeOrderByCreatedAtDesc(subaccount)
                .map(RestaurantPayoutAccount::getRestaurantId)
                .orElseGet(() -> {
                    // Ledger cannot transition without the restaurant lock. An ERROR here
                    // (not a warning) so SUPERADMIN + FINANCE notice: the attempt's debt
                    // state stays stuck until someone restores the payout account.
                    log.error("VendorDebtLedger: no payout account for subaccount {} (attempt {}) - ledger transitions skipped",
                            subaccount, paymentAttemptId);
                    return null;
                });
    }

    private void alertOverRecovery(VendorDebt debt, long excessKobo) {
        log.warn("Over-recovery on debt {} (restaurant={}, order={}, excess={} kobo) - alerting SUPERADMIN+FINANCE",
                debt.getId(), debt.getRestaurantId(), debt.getOrderId(), excessKobo);
        Map<String, String> params = Map.of(
                "orderId",    debt.getOrderId().toString(),
                "debtId",     debt.getId().toString(),
                "excess",     formatNaira(excessKobo)
        );
        NotificationRequestedEvent notif = new NotificationRequestedEvent(
                null, ADMIN_AUDIENCE, ADMIN_CHANNELS,
                "VENDOR_DEBT_OVERRECOVERED_ADMIN", params, clock.instant());
        outbox.write("notification-requested", "VendorDebt", debt.getId().toString(), notif);
    }

    private static String formatNaira(long kobo) {
        return "NGN " + BigDecimal.valueOf(kobo)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
                .toPlainString();
    }
}
