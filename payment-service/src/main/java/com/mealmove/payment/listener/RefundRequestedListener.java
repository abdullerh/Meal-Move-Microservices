package com.mealmove.payment.listener;

import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.model.Refund;
import com.mealmove.payment.model.RefundReason;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.model.VendorDebt;
import com.mealmove.payment.outbox.EventEnvelope;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.service.RefundService;
import com.mealmove.payment.service.VendorDebtService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Consumes {@code refund-requested} from order-service. Opens a refund row (PENDING, so the
 * executor picks it up) and, when the event concerns a vendor-funded reason, records the
 * matching vendor debt as AWAITING_REFUND (recovery starts only once the refund succeeds).
 *
 * <h2>Cross-check reason vs feeBearer</h2>
 * Order-service emits one of three pairings:
 * <ul>
 *   <li>{@code VENDOR_REJECTED}            + {@code VENDOR}  - vendor owes the refunded share and the Paystack fee;</li>
 *   <li>{@code CUSTOMER_CANCELLED_PLACED}  + {@code PLATFORM} - vendor owes only the refunded share;</li>
 *   <li>{@code LATE_PAYMENT}               + {@code PLATFORM} - vendor owes only the refunded share.</li>
 * </ul>
 * Anything else is a <b>sender bug or tampered event</b>. We never auto-refund in that case:
 * we open the refund row as {@code ON_HOLD} (no Paystack call, no debt), alert
 * SUPERADMIN + FINANCE on all channels, and the step g backup scan re-alerts every 24h
 * until an admin resolves it.
 *
 * <h2>Idempotency</h2>
 * The {@code refunds.uq_refunds_attempt} unique index rejects a second refund for the same
 * attempt, and {@code vendor_debts.uq_vendor_debt_refund} rejects a second debt for the
 * same refund. A replay of the same {@code refund-requested} envelope therefore ends up as
 * a no-op through those conflicts.
 *
 * <h2>No Paystack call here</h2>
 * The listener's work is purely DB + outbox. {@link com.mealmove.payment.service.RefundExecutor}
 * picks the new row up on its next schedule and makes the refund call.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RefundRequestedListener {

    private static final TypeReference<EventEnvelope<RefundRequestedPayload>> TYPE = new TypeReference<>() {};

    /** Audience for the ON_HOLD cross-check alert. All channels - this is money moving wrong. */
    private static final Set<String> ADMIN_AUDIENCE = Set.of("SUPERADMIN", "FINANCE");
    private static final Set<String> ADMIN_CHANNELS = Set.of("IN_APP", "EMAIL");
    private static final Set<String> VENDOR_CHANNELS = Set.of("IN_APP", "EMAIL", "SMS");

    private final ObjectMapper objectMapper;
    private final RefundService refundService;
    private final VendorDebtService vendorDebtService;
    private final PaymentAttemptRepository attempts;
    private final RestaurantPayoutAccountRepository payoutAccounts;
    private final OutboxWriter outbox;
    private final Clock clock;
    @Autowired @Lazy private RefundRequestedListener self;

    @KafkaListener(topics = "refund-requested", groupId = "payment-service")
    public void onRefundRequested(String raw) {
        EventEnvelope<RefundRequestedPayload> envelope;
        try {
            envelope = objectMapper.readValue(raw, TYPE);
        } catch (StreamReadException | DatabindException ex) {
            // Malformed messages must not block the partition. Open item 4 in CLAUDE.md
            // tracks the dead-letter topic; until it lands, WARN and drop is the policy.
            log.warn("Malformed refund-requested envelope dropped: {}", ex.getMessage());
            return;
        }
        RefundRequestedPayload p = envelope.payload();
        if (p == null || p.orderId() == null || p.amount() == null
                || p.reason() == null || p.feeBearer() == null) {
            log.warn("refund-requested envelope {} had an unusable payload - dropping",
                    envelope.eventId());
            return;
        }
        self.apply(envelope.eventId(), p);
    }

    /**
     * Single-transaction apply: open the refund (PENDING or ON_HOLD), create any debt,
     * and queue the vendor notification. Already-exists conflicts from a replay are
     * caught and treated as no-ops.
     */
    @Transactional
    public void apply(UUID eventId, RefundRequestedPayload p) {
        PaymentAttempt attempt = attempts.findSuccessForOrder(p.orderId()).orElse(null);
        if (attempt == null) {
            log.warn("refund-requested {} for order {} has no SUCCESS attempt - alert only",
                    eventId, p.orderId());
            alertMissingSuccessAttempt(eventId, p);
            return;
        }

        long amountKobo = toKoboExact(p.amount());
        RefundReason mapped = mapReason(p.reason());
        boolean crossCheckOk = mapped != null && isExpectedFeeBearer(mapped, p.feeBearer());

        try {
            if (!crossCheckOk) {
                Refund onHold = refundService.openOnHold(attempt.getId(), amountKobo,
                        safeReason(mapped),
                        "CROSS_CHECK_MISMATCH",
                        "refund-requested reason=" + p.reason() + " feeBearer=" + p.feeBearer()
                                + " on attempt " + attempt.getReference());
                alertRefundOnHold(eventId, p, attempt, onHold);
                return;
            }

            // Refund first: the customer gets paid whether or not we can line up the
            // vendor-side ledger behind it. The debt and the notification only run after
            // the refund row is in place.
            Refund refund = refundService.open(attempt.getId(), amountKobo, mapped);

            if (!mapped.createsVendorDebt()) {
                // DOUBLE_CHARGE / MISMATCH flow is driven elsewhere; the three vendor-facing
                // reasons are what carry debt. Nothing further to do for other reasons.
                return;
            }

            RestaurantPayoutAccount payout = resolveRestaurant(attempt);
            if (payout == null) {
                // Can't find the restaurant behind the attempt's subaccount: refund stands,
                // skip the debt, alert admins. Shouldn't happen on Part-2+ attempts.
                log.error("Could not resolve restaurant for attempt {} (subaccount={}) - refund opened, skipping debt",
                        attempt.getId(), attempt.getSubaccountCode());
                alertUnresolvedRestaurant(eventId, p, attempt);
                return;
            }

            long debtKobo = computeDebtKobo(attempt, mapped);
            if (debtKobo <= 0) {
                // No net share to recover (unusual, e.g. a Paystack fee that ate the whole
                // vendor share). Skip debt silently; refund still stands.
                log.info("Computed vendor debt for refund {} is {} kobo - skipping debt row",
                        refund.getId(), debtKobo);
                return;
            }

            VendorDebt debt = vendorDebtService.recordAwaitingRefund(
                    payout.getRestaurantId(), p.orderId(), refund.getId(),
                    debtKobo, mapped);

            notifyVendorDebtRecorded(payout.getOwnerUserId(), debt);

        } catch (ApiException conflict) {
            if ("REFUND_ALREADY_EXISTS".equals(conflict.getCode())) {
                log.info("refund-requested {} for order {} already processed (refund exists on attempt {})",
                        eventId, p.orderId(), attempt.getReference());
                return;
            }
            throw conflict;
        }
    }

    /** Null-safe reason for the ON_HOLD row when the event's reason didn't map at all. */
    private static RefundReason safeReason(RefundReason mapped) {
        return mapped == null ? RefundReason.VENDOR_REJECTION : mapped;
    }

    private static RefundReason mapReason(String eventReason) {
        return switch (eventReason) {
            case "VENDOR_REJECTED"           -> RefundReason.VENDOR_REJECTION;
            case "CUSTOMER_CANCELLED_PLACED" -> RefundReason.CUSTOMER_CANCEL_PLACED;
            case "LATE_PAYMENT"              -> RefundReason.LATE_PAYMENT;
            default                          -> null;
        };
    }

    private static boolean isExpectedFeeBearer(RefundReason reason, String feeBearer) {
        return switch (reason) {
            case VENDOR_REJECTION        -> "VENDOR".equals(feeBearer);
            case CUSTOMER_CANCEL_PLACED  -> "PLATFORM".equals(feeBearer);
            case LATE_PAYMENT            -> "PLATFORM".equals(feeBearer);
            case DOUBLE_CHARGE, MISMATCH -> false;
        };
    }

    private RestaurantPayoutAccount resolveRestaurant(PaymentAttempt attempt) {
        String subCode = attempt.getSubaccountCode();
        if (subCode == null) return null;
        return payoutAccounts.findFirstBySubaccountCodeOrderByCreatedAtDesc(subCode).orElse(null);
    }

    /**
     * Debt a vendor owes Meal Move after a refund. Platform pays the customer in full from
     * the main balance; Paystack does not return the processing fee.
     *
     * <p>From Paystack's split with {@code bearer: "account"}: on a successful attempt of
     * amount X, the main account received T, the vendor's subaccount received (X - T), and
     * Meal Move paid the Paystack fee F out of its T share. On refund the customer gets X
     * back from the main balance, so the vendor-side loss is their subaccount share
     * (X - T). Meal Move pays F at payment time; on a vendor rejection the vendor repays
     * it, otherwise Meal Move absorbs it.
     *
     * <ul>
     *   <li>{@code VENDOR_REJECTION} - vendor is at fault, so they also repay the fee:
     *       {@code X - T + F} (= their subaccount share plus the Paystack fee).</li>
     *   <li>{@code CUSTOMER_CANCEL_PLACED} / {@code LATE_PAYMENT} - Meal Move absorbs the
     *       fee; vendor only owes back their subaccount share: {@code X - T}.</li>
     * </ul>
     */
    static long computeDebtKobo(PaymentAttempt attempt, RefundReason reason) {
        long x = attempt.getAmountKobo();
        long t = attempt.getTransactionChargeKobo() == null ? 0L : attempt.getTransactionChargeKobo();
        long fRaw = attempt.getPaystackFeeKobo() != null
                ? attempt.getPaystackFeeKobo()
                : (attempt.getEstimatedFeeKobo() == null ? 0L : attempt.getEstimatedFeeKobo());
        long f = Math.max(fRaw, 0L);
        return switch (reason) {
            case VENDOR_REJECTION        -> x - t + f;         // subaccount share + fee
            case CUSTOMER_CANCEL_PLACED,
                 LATE_PAYMENT             -> x - t;             // subaccount share only
            case DOUBLE_CHARGE, MISMATCH -> 0L;
        };
    }

    private void notifyVendorDebtRecorded(UUID ownerUserId, VendorDebt debt) {
        long debtKobo = debt.getOriginalKobo();
        long first    = percentOfKobo(debtKobo, 30);
        long speedup50 = percentOfKobo(debtKobo, 50);
        Map<String, String> params = Map.of(
                "orderId",        debt.getOrderId().toString(),
                "debtAmount",     formatNaira(debtKobo),
                "reasonPlain",    plainReason(debt.getReason()),
                "firstDeduction", formatNaira(first),
                "speedup50",      formatNaira(speedup50),
                "speedup100",     formatNaira(debtKobo)
        );
        outbox.write("notification-requested", "VendorDebt", debt.getId().toString(),
                new NotificationRequestedEvent(ownerUserId, null, VENDOR_CHANNELS,
                        "VENDOR_DEBT_RECORDED", params, clock.instant()));
    }

    /** Half-up rounding at the kobo level matches the planner's step-d behaviour. */
    private static long percentOfKobo(long kobo, int percent) {
        BigDecimal bd = BigDecimal.valueOf(kobo)
                .multiply(BigDecimal.valueOf(percent))
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP);
        return bd.longValueExact();
    }

    private void alertRefundOnHold(UUID eventId, RefundRequestedPayload p,
                                    PaymentAttempt attempt, Refund onHold) {
        Map<String, String> params = Map.of(
                "refundId",    onHold.getId().toString(),
                "orderId",     p.orderId().toString(),
                "amount",      formatNaira(toKoboExact(p.amount())),
                "reason",      p.reason(),
                "feeBearer",   p.feeBearer(),
                "attemptRef",  attempt.getReference()
        );
        outbox.write("notification-requested", "Refund", onHold.getId().toString(),
                new NotificationRequestedEvent(null, ADMIN_AUDIENCE, ADMIN_CHANNELS,
                        "REFUND_ON_HOLD_ADMIN", params, clock.instant()));
        log.error("refund-requested {} cross-check failed: reason={} feeBearer={} - refund {} ON_HOLD, alerted SUPERADMIN+FINANCE",
                eventId, p.reason(), p.feeBearer(), onHold.getId());
    }

    private void alertMissingSuccessAttempt(UUID eventId, RefundRequestedPayload p) {
        // No SUCCESS attempt and no refund row to reference: fill the template's structural
        // placeholders with "n/a" so the safety net doesn't reject the message.
        Map<String, String> params = Map.of(
                "orderId",    p.orderId().toString(),
                "amount",     formatNaira(toKoboExact(p.amount())),
                "reason",     p.reason(),
                "feeBearer",  p.feeBearer(),
                "refundId",   "n/a (no SUCCESS attempt on this order)",
                "attemptRef", "n/a"
        );
        outbox.write("notification-requested", "Order", p.orderId().toString(),
                new NotificationRequestedEvent(null, ADMIN_AUDIENCE, ADMIN_CHANNELS,
                        "REFUND_ON_HOLD_ADMIN", params, clock.instant()));
    }

    private void alertUnresolvedRestaurant(UUID eventId, RefundRequestedPayload p,
                                            PaymentAttempt attempt) {
        // Distinct from REFUND_ON_HOLD_ADMIN: the refund IS going to Paystack here, we just
        // couldn't attach a vendor debt. A separate template keeps the admin-facing text
        // accurate instead of saying "refund not sent to Paystack".
        Map<String, String> params = Map.of(
                "orderId",    p.orderId().toString(),
                "attemptRef", attempt.getReference()
        );
        outbox.write("notification-requested", "Order", p.orderId().toString(),
                new NotificationRequestedEvent(null, ADMIN_AUDIENCE, ADMIN_CHANNELS,
                        "VENDOR_DEBT_UNRESOLVED_ADMIN", params, clock.instant()));
    }

    private static String plainReason(RefundReason r) {
        return switch (r) {
            case VENDOR_REJECTION        -> "you rejected this order";
            case CUSTOMER_CANCEL_PLACED  -> "the customer cancelled before you accepted";
            case LATE_PAYMENT            -> "the payment arrived after the order expired";
            case DOUBLE_CHARGE, MISMATCH -> "a payment correction";
        };
    }

    private static long toKoboExact(BigDecimal naira) {
        BigDecimal kobo = naira.setScale(2, RoundingMode.UNNECESSARY)
                               .movePointRight(2);
        return kobo.longValueExact();
    }

    private static String formatNaira(long kobo) {
        BigDecimal naira = BigDecimal.valueOf(kobo).movePointLeft(2)
                .setScale(2, RoundingMode.HALF_UP);
        return "NGN " + naira.toPlainString();
    }

    /**
     * Mirror of order-service's {@code RefundRequestedEvent} shape (field names only; the
     * enums are carried as strings so the two services don't share types).
     */
    public record RefundRequestedPayload(UUID orderId, BigDecimal amount, String reason,
                                          String feeBearer, Instant requestedAt) {}
}
