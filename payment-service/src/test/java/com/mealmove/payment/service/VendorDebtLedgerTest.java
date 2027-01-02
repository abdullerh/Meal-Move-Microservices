package com.mealmove.payment.service;

import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.model.AttemptStatus;
import com.mealmove.payment.model.PaymentAttempt;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.model.VendorDebt;
import com.mealmove.payment.model.VendorDebtStatus;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PaymentAttemptRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.repository.RestaurantPayoutLockRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VendorDebtLedgerTest {

    @Mock VendorDebtService vendorDebts;
    @Mock PaymentAttemptRepository attempts;
    @Mock RestaurantPayoutAccountRepository payoutAccounts;
    @Mock RestaurantPayoutLockRepository restaurantLocks;
    @Mock OutboxWriter outbox;

    private final Clock clock = Clock.fixed(Instant.parse("2027-01-02T10:00:00Z"), ZoneOffset.UTC);
    private VendorDebtLedger ledger;

    private static final UUID ATTEMPT_ID    = UUID.fromString("aaaaaaaa-1111-1111-1111-111111111111");
    private static final UUID RESTAURANT_ID = UUID.fromString("bbbbbbbb-2222-2222-2222-222222222222");
    private static final UUID REFUND_ID     = UUID.fromString("cccccccc-3333-3333-3333-333333333333");
    private static final UUID DEBT_ID       = UUID.fromString("dddddddd-4444-4444-4444-444444444444");
    private static final UUID ORDER_ID      = UUID.fromString("eeeeeeee-5555-5555-5555-555555555555");
    private static final String SUBACCOUNT  = "ACCT_live";

    @BeforeEach
    void setUp() {
        ledger = new VendorDebtLedger(vendorDebts, attempts, payoutAccounts, restaurantLocks, outbox, clock);
    }

    @Test
    void onAttemptSucceeded_locks_restaurant_before_delegating() {
        stubAttemptAndRestaurant();

        ledger.onAttemptSucceeded(ATTEMPT_ID);

        InOrder order = inOrder(restaurantLocks, vendorDebts);
        order.verify(restaurantLocks).ensureRow(RESTAURANT_ID);
        order.verify(restaurantLocks).lock(RESTAURANT_ID);
        order.verify(vendorDebts).recoverForAttempt(eq(ATTEMPT_ID), any());
    }

    @Test
    void onAttemptSucceeded_writes_overrecovered_admin_notification_when_handler_fires() {
        stubAttemptAndRestaurant();
        VendorDebt closed = VendorDebt.builder()
                .id(DEBT_ID)
                .restaurantId(RESTAURANT_ID)
                .orderId(ORDER_ID)
                .status(VendorDebtStatus.CLOSED)
                .build();
        doAnswer(invocation -> {
            VendorDebtService.OverRecoveryHandler h = invocation.getArgument(1);
            h.onExcess(closed, 97_251L);
            return null;
        }).when(vendorDebts).recoverForAttempt(eq(ATTEMPT_ID), any());

        ledger.onAttemptSucceeded(ATTEMPT_ID);

        ArgumentCaptor<NotificationRequestedEvent> notif =
                ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("VendorDebt"),
                eq(DEBT_ID.toString()), notif.capture());
        assertThat(notif.getValue().template()).isEqualTo("VENDOR_DEBT_OVERRECOVERED_ADMIN");
        assertThat(notif.getValue().userId()).isNull();
        assertThat(notif.getValue().audienceRoles()).containsExactlyInAnyOrder("SUPERADMIN", "FINANCE");
        assertThat(notif.getValue().channels()).containsExactlyInAnyOrder("IN_APP", "EMAIL");
        assertThat(notif.getValue().params())
                .containsEntry("orderId", ORDER_ID.toString())
                .containsEntry("debtId", DEBT_ID.toString())
                .containsEntry("excess", "NGN 972.51");
    }

    @Test
    void onAttemptTerminalNoRecovery_locks_and_releases() {
        stubAttemptAndRestaurant();

        ledger.onAttemptTerminalNoRecovery(ATTEMPT_ID);

        InOrder order = inOrder(restaurantLocks, vendorDebts);
        order.verify(restaurantLocks).ensureRow(RESTAURANT_ID);
        order.verify(restaurantLocks).lock(RESTAURANT_ID);
        order.verify(vendorDebts).releaseReservations(ATTEMPT_ID);
    }

    @Test
    void onRefundSucceeded_locks_then_activates_awaiting_debt_and_reverses_recoveries() {
        stubAttemptAndRestaurant();

        ledger.onRefundSucceeded(REFUND_ID, ATTEMPT_ID);

        InOrder order = inOrder(restaurantLocks, vendorDebts);
        order.verify(restaurantLocks).ensureRow(RESTAURANT_ID);
        order.verify(restaurantLocks).lock(RESTAURANT_ID);
        order.verify(vendorDebts).activateOnRefundSucceeded(REFUND_ID);
        order.verify(vendorDebts).reverseRecoveries(ATTEMPT_ID);
    }

    @Test
    void onRefundFailed_locks_then_cancels_the_awaiting_debt() {
        stubAttemptAndRestaurant();

        ledger.onRefundFailed(REFUND_ID, ATTEMPT_ID);

        InOrder order = inOrder(restaurantLocks, vendorDebts);
        order.verify(restaurantLocks).ensureRow(RESTAURANT_ID);
        order.verify(restaurantLocks).lock(RESTAURANT_ID);
        order.verify(vendorDebts).cancelOnRefundFailed(REFUND_ID);
    }

    @Test
    void no_payout_account_on_subaccount_skips_everything() {
        PaymentAttempt attempt = attempt();
        when(attempts.findById(ATTEMPT_ID)).thenReturn(Optional.of(attempt));
        when(payoutAccounts.findFirstBySubaccountCodeOrderByCreatedAtDesc(SUBACCOUNT))
                .thenReturn(Optional.empty());

        ledger.onAttemptSucceeded(ATTEMPT_ID);

        verifyNoInteractions(restaurantLocks);
        verify(vendorDebts, never()).recoverForAttempt(any(), any());
    }

    @Test
    void no_attempt_found_skips_everything() {
        when(attempts.findById(ATTEMPT_ID)).thenReturn(Optional.empty());

        ledger.onAttemptSucceeded(ATTEMPT_ID);

        verifyNoInteractions(restaurantLocks);
        verify(vendorDebts, never()).recoverForAttempt(any(), any());
    }

    private void stubAttemptAndRestaurant() {
        when(attempts.findById(ATTEMPT_ID)).thenReturn(Optional.of(attempt()));
        RestaurantPayoutAccount primary = RestaurantPayoutAccount.builder()
                .id(UUID.randomUUID())
                .restaurantId(RESTAURANT_ID)
                .status(PayoutAccountStatus.ACTIVE)
                .primary(true)
                .subaccountCode(SUBACCOUNT)
                .build();
        when(payoutAccounts.findFirstBySubaccountCodeOrderByCreatedAtDesc(SUBACCOUNT))
                .thenReturn(Optional.of(primary));
    }

    private PaymentAttempt attempt() {
        return PaymentAttempt.builder()
                .id(ATTEMPT_ID)
                .orderId(ORDER_ID)
                .status(AttemptStatus.SUCCESS)
                .subaccountCode(SUBACCOUNT)
                .build();
    }
}
