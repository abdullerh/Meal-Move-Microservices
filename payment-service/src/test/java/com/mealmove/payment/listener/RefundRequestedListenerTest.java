package com.mealmove.payment.listener;

import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.AttemptStatus;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.Refund;
import com.mealmove.payment.model.RefundReason;
import com.mealmove.payment.model.RefundStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.model.VendorDebt;
import com.mealmove.payment.model.VendorDebtStatus;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.service.RefundService;
import com.mealmove.payment.service.VendorDebtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RefundRequestedListenerTest {

    @Mock RefundService refundService;
    @Mock VendorDebtService vendorDebtService;
    @Mock PaymentAttemptRepository attempts;
    @Mock RestaurantPayoutAccountRepository payoutAccounts;
    @Mock OutboxWriter outbox;

    private final ObjectMapper om = JsonMapper.builder().build();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-29T10:00:00Z"), ZoneOffset.UTC);

    private RefundRequestedListener listener;

    private static final UUID ORDER_ID      = UUID.fromString("aaaaaaaa-1111-1111-1111-111111111111");
    private static final UUID ATTEMPT_ID    = UUID.fromString("bbbbbbbb-2222-2222-2222-222222222222");
    private static final UUID REFUND_ID     = UUID.fromString("cccccccc-3333-3333-3333-333333333333");
    private static final UUID DEBT_ID       = UUID.fromString("dddddddd-4444-4444-4444-444444444444");
    private static final UUID RESTAURANT_ID = UUID.fromString("eeeeeeee-5555-5555-5555-555555555555");
    private static final UUID OWNER_ID      = UUID.fromString("ffffffff-6666-6666-6666-666666666666");
    private static final String SUBACCOUNT  = "ACCT_test_subaccount";
    // Attempt split numbers (match the live Paystack test run on 2026-12-27):
    //   X = 555_000, T = 64_162, F = 18_325
    // Vendor-reject debt = X - T + F  = 509_163  (subaccount share + fee, vendor eats both)
    // Cancel/late debt   = X - T      = 490_838  (subaccount share; Meal Move absorbs the fee)
    private static final long X         = 555_000L;
    private static final long T         = 64_162L;
    private static final long F         = 18_325L;
    private static final long DEBT_VR   = X - T + F;
    private static final long DEBT_CP   = X - T;

    @BeforeEach
    void setUp() {
        listener = new RefundRequestedListener(om, refundService, vendorDebtService,
                attempts, payoutAccounts, outbox, clock);
        ReflectionTestUtils.setField(listener, "self", listener);
    }

    // --- happy path (match + vendor debt) -----------------------------

    @Test
    void vendor_rejection_opens_pending_refund_records_awaiting_debt_and_notifies_owner() {
        PaymentAttempt attempt = successAttempt();
        when(attempts.findSuccessForOrder(ORDER_ID)).thenReturn(Optional.of(attempt));
        when(payoutAccounts.findFirstBySubaccountCodeOrderByCreatedAtDesc(SUBACCOUNT))
                .thenReturn(Optional.of(payoutAccount()));
        when(refundService.open(ATTEMPT_ID, X, RefundReason.VENDOR_REJECTION))
                .thenReturn(refund(RefundStatus.REFUND_PENDING));
        when(vendorDebtService.recordAwaitingRefund(eq(RESTAURANT_ID), eq(ORDER_ID),
                eq(REFUND_ID), eq(DEBT_VR), eq(RefundReason.VENDOR_REJECTION)))
                .thenReturn(debt(RefundReason.VENDOR_REJECTION, DEBT_VR));

        listener.onRefundRequested(envelope("VENDOR_REJECTED", "VENDOR", "5550.00"));

        verify(refundService).open(ATTEMPT_ID, X, RefundReason.VENDOR_REJECTION);
        verify(vendorDebtService).recordAwaitingRefund(
                RESTAURANT_ID, ORDER_ID, REFUND_ID, DEBT_VR, RefundReason.VENDOR_REJECTION);
        verify(refundService, never()).openOnHold(any(), anyLong(), any(), any(), any());

        // The vendor notification goes to the resolved owner on all three channels with the
        // VENDOR_DEBT_RECORDED template name and the correct schedule params.
        ArgumentCaptor<NotificationRequestedEvent> notif = ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("VendorDebt"),
                eq(DEBT_ID.toString()), notif.capture());
        assertThat(notif.getValue().userId()).isEqualTo(OWNER_ID);
        assertThat(notif.getValue().audienceRoles()).isNull();
        assertThat(notif.getValue().template()).isEqualTo("VENDOR_DEBT_RECORDED");
        assertThat(notif.getValue().channels()).containsExactlyInAnyOrder("IN_APP", "EMAIL", "SMS");
        assertThat(notif.getValue().params())
                .containsEntry("orderId", ORDER_ID.toString())
                .containsEntry("debtAmount", "NGN 5091.63")
                .containsEntry("reasonPlain", "you rejected this order")
                .containsEntry("firstDeduction", "NGN 1527.49")
                .containsEntry("speedup50", "NGN 2545.82")
                .containsEntry("speedup100", "NGN 5091.63");
    }

    @Test
    void customer_cancel_placed_with_platform_feeBearer_creates_debt_minus_fee() {
        PaymentAttempt attempt = successAttempt();
        when(attempts.findSuccessForOrder(ORDER_ID)).thenReturn(Optional.of(attempt));
        when(payoutAccounts.findFirstBySubaccountCodeOrderByCreatedAtDesc(SUBACCOUNT))
                .thenReturn(Optional.of(payoutAccount()));
        when(refundService.open(ATTEMPT_ID, X, RefundReason.CUSTOMER_CANCEL_PLACED))
                .thenReturn(refund(RefundStatus.REFUND_PENDING));
        when(vendorDebtService.recordAwaitingRefund(any(), any(), any(), anyLong(), any()))
                .thenReturn(debt(RefundReason.CUSTOMER_CANCEL_PLACED, DEBT_CP));

        listener.onRefundRequested(envelope("CUSTOMER_CANCELLED_PLACED", "PLATFORM", "5550.00"));

        verify(refundService).open(ATTEMPT_ID, X, RefundReason.CUSTOMER_CANCEL_PLACED);
        verify(vendorDebtService).recordAwaitingRefund(
                RESTAURANT_ID, ORDER_ID, REFUND_ID, DEBT_CP, RefundReason.CUSTOMER_CANCEL_PLACED);
    }

    @Test
    void late_payment_with_platform_feeBearer_creates_debt_minus_fee() {
        PaymentAttempt attempt = successAttempt();
        when(attempts.findSuccessForOrder(ORDER_ID)).thenReturn(Optional.of(attempt));
        when(payoutAccounts.findFirstBySubaccountCodeOrderByCreatedAtDesc(SUBACCOUNT))
                .thenReturn(Optional.of(payoutAccount()));
        when(refundService.open(ATTEMPT_ID, X, RefundReason.LATE_PAYMENT))
                .thenReturn(refund(RefundStatus.REFUND_PENDING));
        when(vendorDebtService.recordAwaitingRefund(any(), any(), any(), anyLong(), any()))
                .thenReturn(debt(RefundReason.LATE_PAYMENT, DEBT_CP));

        listener.onRefundRequested(envelope("LATE_PAYMENT", "PLATFORM", "5550.00"));

        verify(refundService).open(ATTEMPT_ID, X, RefundReason.LATE_PAYMENT);
        verify(vendorDebtService).recordAwaitingRefund(
                RESTAURANT_ID, ORDER_ID, REFUND_ID, DEBT_CP, RefundReason.LATE_PAYMENT);
    }

    @Test
    void unresolved_restaurant_still_opens_refund_skips_debt_and_alerts_admins() {
        PaymentAttempt attempt = successAttempt();
        when(attempts.findSuccessForOrder(ORDER_ID)).thenReturn(Optional.of(attempt));
        when(payoutAccounts.findFirstBySubaccountCodeOrderByCreatedAtDesc(SUBACCOUNT))
                .thenReturn(Optional.empty());
        when(refundService.open(ATTEMPT_ID, X, RefundReason.VENDOR_REJECTION))
                .thenReturn(refund(RefundStatus.REFUND_PENDING));

        listener.onRefundRequested(envelope("VENDOR_REJECTED", "VENDOR", "5550.00"));

        // Refund still opens - the customer must be paid regardless of our ledger problem.
        verify(refundService).open(ATTEMPT_ID, X, RefundReason.VENDOR_REJECTION);
        // Debt skipped.
        verify(vendorDebtService, never()).recordAwaitingRefund(any(), any(), any(), anyLong(), any());
        // Admin alert emitted on a distinct template whose text matches the situation
        // (refund IS going to Paystack; only the vendor debt was skipped).
        ArgumentCaptor<NotificationRequestedEvent> notif = ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("Order"),
                eq(ORDER_ID.toString()), notif.capture());
        assertThat(notif.getValue().audienceRoles()).containsExactlyInAnyOrder("SUPERADMIN", "FINANCE");
        assertThat(notif.getValue().template()).isEqualTo("VENDOR_DEBT_UNRESOLVED_ADMIN");
        assertThat(notif.getValue().params())
                .containsEntry("orderId", ORDER_ID.toString())
                .containsEntry("attemptRef", "MM-" + ORDER_ID + "-1");
    }

    // --- cross-check mismatches land ON_HOLD ---------------------------

    @Test
    void vendor_rejection_with_platform_bearer_is_mismatch_and_opens_on_hold_no_debt() {
        PaymentAttempt attempt = successAttempt();
        when(attempts.findSuccessForOrder(ORDER_ID)).thenReturn(Optional.of(attempt));
        when(refundService.openOnHold(eq(ATTEMPT_ID), eq(555_000L),
                eq(RefundReason.VENDOR_REJECTION), anyString(), anyString()))
                .thenReturn(onHoldRefund());

        listener.onRefundRequested(envelope("VENDOR_REJECTED", "PLATFORM", "5550.00"));

        verify(refundService).openOnHold(eq(ATTEMPT_ID), eq(555_000L),
                eq(RefundReason.VENDOR_REJECTION), anyString(), anyString());
        verify(refundService, never()).open(any(), anyLong(), any());
        verify(vendorDebtService, never()).recordAwaitingRefund(any(), any(), any(), anyLong(), any());
        // Admin alert published through outbox with SUPERADMIN+FINANCE audience.
        ArgumentCaptor<NotificationRequestedEvent> notif = ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("Refund"), anyString(), notif.capture());
        assertThat(notif.getValue().audienceRoles()).containsExactlyInAnyOrder("SUPERADMIN", "FINANCE");
        assertThat(notif.getValue().template()).isEqualTo("REFUND_ON_HOLD_ADMIN");
    }

    @Test
    void late_payment_with_vendor_bearer_is_mismatch_and_opens_on_hold() {
        PaymentAttempt attempt = successAttempt();
        when(attempts.findSuccessForOrder(ORDER_ID)).thenReturn(Optional.of(attempt));
        when(refundService.openOnHold(eq(ATTEMPT_ID), eq(555_000L),
                eq(RefundReason.LATE_PAYMENT), anyString(), anyString()))
                .thenReturn(onHoldRefund());

        listener.onRefundRequested(envelope("LATE_PAYMENT", "VENDOR", "5550.00"));

        verify(refundService).openOnHold(eq(ATTEMPT_ID), eq(555_000L),
                eq(RefundReason.LATE_PAYMENT), anyString(), anyString());
    }

    @Test
    void unknown_reason_is_mismatch_and_opens_on_hold() {
        PaymentAttempt attempt = successAttempt();
        when(attempts.findSuccessForOrder(ORDER_ID)).thenReturn(Optional.of(attempt));
        when(refundService.openOnHold(any(), anyLong(), any(), anyString(), anyString()))
                .thenReturn(onHoldRefund());

        listener.onRefundRequested(envelope("SOMETHING_ELSE", "VENDOR", "5550.00"));

        verify(refundService).openOnHold(any(), anyLong(), any(), anyString(), anyString());
        verify(refundService, never()).open(any(), anyLong(), any());
    }

    // --- idempotency ---------------------------------------------------

    @Test
    void replay_of_same_event_is_noop_through_refund_already_exists() {
        PaymentAttempt attempt = successAttempt();
        when(attempts.findSuccessForOrder(ORDER_ID)).thenReturn(Optional.of(attempt));
        when(refundService.open(any(), anyLong(), any()))
                .thenThrow(ApiException.conflict("REFUND_ALREADY_EXISTS", "already"));

        listener.onRefundRequested(envelope("VENDOR_REJECTED", "VENDOR", "5550.00"));

        verify(vendorDebtService, never()).recordAwaitingRefund(any(), any(), any(), anyLong(), any());
        // No vendor notification emitted on a replay.
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    // --- degraded paths -----------------------------------------------

    @Test
    void no_success_attempt_on_the_order_alerts_admins_and_does_nothing_else() {
        when(attempts.findSuccessForOrder(ORDER_ID)).thenReturn(Optional.empty());

        listener.onRefundRequested(envelope("VENDOR_REJECTED", "VENDOR", "5550.00"));

        verify(refundService, never()).open(any(), anyLong(), any());
        verify(refundService, never()).openOnHold(any(), anyLong(), any(), any(), any());
        verify(outbox).write(eq("notification-requested"), eq("Order"), anyString(), any());
    }

    @Test
    void malformed_envelope_is_dropped_without_throwing() {
        listener.onRefundRequested("{{not json");
        verify(refundService, never()).open(any(), anyLong(), any());
        verify(refundService, never()).openOnHold(any(), anyLong(), any(), any(), any());
    }

    @Test
    void envelope_with_missing_fields_is_dropped_without_throwing() {
        String bad = """
                {"eventId":"11111111-1111-1111-1111-111111111111","eventType":"RefundRequested",
                 "occurredAt":"2026-12-29T10:00:00Z","aggregateId":"abc","payload":{"orderId":null}}
                """;
        listener.onRefundRequested(bad);
        verify(refundService, never()).open(any(), anyLong(), any());
    }

    // --- fixtures ------------------------------------------------------

    private String envelope(String reason, String feeBearer, String amount) {
        return """
                {
                  "eventId":"11111111-1111-1111-1111-111111111111",
                  "eventType":"RefundRequested",
                  "occurredAt":"2026-12-29T10:00:00Z",
                  "aggregateId":"%s",
                  "payload":{
                    "orderId":"%s",
                    "amount":%s,
                    "reason":"%s",
                    "feeBearer":"%s",
                    "requestedAt":"2026-12-29T10:00:00Z"
                  }
                }""".formatted(ORDER_ID, ORDER_ID, amount, reason, feeBearer);
    }

    private PaymentAttempt successAttempt() {
        return PaymentAttempt.builder()
                .id(ATTEMPT_ID)
                .orderId(ORDER_ID)
                .customerId(UUID.randomUUID())
                .attemptNo(1)
                .reference("MM-" + ORDER_ID + "-1")
                .amountKobo(X)
                .transactionChargeKobo(T)
                .paystackFeeKobo(F)
                .currency("NGN")
                .status(AttemptStatus.SUCCESS)
                .subaccountCode(SUBACCOUNT)
                .initializedAt(Instant.now())
                .build();
    }

    private RestaurantPayoutAccount payoutAccount() {
        return RestaurantPayoutAccount.builder()
                .id(UUID.randomUUID())
                .restaurantId(RESTAURANT_ID)
                .ownerUserId(OWNER_ID)
                .bankName("Test Bank")
                .bankCode("057")
                .accountLast4("0001")
                .accountName("Test Vendor")
                .subaccountCode(SUBACCOUNT)
                .status(PayoutAccountStatus.ACTIVE)
                .primary(true)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    private Refund refund(RefundStatus status) {
        return Refund.builder()
                .id(REFUND_ID)
                .paymentAttemptId(ATTEMPT_ID)
                .amountKobo(X)
                .reason(RefundReason.VENDOR_REJECTION)
                .status(status)
                .build();
    }

    private Refund onHoldRefund() {
        return Refund.builder()
                .id(REFUND_ID)
                .paymentAttemptId(ATTEMPT_ID)
                .amountKobo(X)
                .reason(RefundReason.VENDOR_REJECTION)
                .status(RefundStatus.ON_HOLD)
                .build();
    }

    private VendorDebt debt(RefundReason reason, long debtKobo) {
        return VendorDebt.builder()
                .id(DEBT_ID)
                .restaurantId(RESTAURANT_ID)
                .orderId(ORDER_ID)
                .refundId(REFUND_ID)
                .originalKobo(debtKobo)
                .outstandingKobo(debtKobo)
                .reservedKobo(0L)
                .installmentIndex((short) 0)
                .status(VendorDebtStatus.AWAITING_REFUND)
                .reason(reason)
                .build();
    }
}
