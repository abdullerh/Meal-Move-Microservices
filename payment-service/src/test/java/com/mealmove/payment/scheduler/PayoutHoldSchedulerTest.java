package com.mealmove.payment.scheduler;

import com.mealmove.payment.config.PayoutProperties;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.event.PayoutReadyChangedEvent;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.PayoutConfirmation;
import com.mealmove.payment.model.PayoutConfirmationStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PayoutConfirmationRepository;
import com.mealmove.payment.repository.PayoutHoldCancelTokenRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.repository.RestaurantPayoutLockRepository;
import com.mealmove.payment.service.PayoutLifecycleService;
import com.mealmove.payment.service.PayoutTokenGenerator;
import com.mealmove.payment.service.PaystackClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayoutHoldSchedulerTest {

    @Mock RestaurantPayoutAccountRepository accounts;
    @Mock PayoutConfirmationRepository confirmations;
    @Mock PayoutHoldCancelTokenRepository tokens;
    @Mock RestaurantPayoutLockRepository locks;
    @Mock PaystackClient paystack;
    @Mock OutboxWriter outbox;

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC);
    private final PayoutProperties props = new PayoutProperties(
            "https://app.mealmove.dev", 60_000, Duration.ofHours(24));
    private final PayoutTokenGenerator tokenGenerator = new PayoutTokenGenerator(new ZeroRandom());
    private PayoutLifecycleService lifecycle;
    private PayoutHoldScheduler scheduler;

    private static final UUID RESTAURANT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID OWNER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @BeforeEach
    void setUp() {
        lifecycle = new PayoutLifecycleService(accounts, tokens, tokenGenerator, outbox, props, clock);
        scheduler = new PayoutHoldScheduler(accounts, confirmations, locks, lifecycle,
                paystack, outbox, props, clock);
        ReflectionTestUtils.setField(scheduler, "self", scheduler);
    }

    private RestaurantPayoutAccount pendingActivation(UUID id, Instant holdUntil) {
        return RestaurantPayoutAccount.builder()
                .id(id).restaurantId(RESTAURANT_ID).ownerUserId(OWNER_ID)
                .bankName("058").bankCode("058").accountLast4("6789")
                .accountName("SHUAIBU").subaccountCode("ACCT_" + id)
                .status(PayoutAccountStatus.PENDING_ACTIVATION)
                .holdUntil(holdUntil)
                .confirmedAt(clock.instant().minus(Duration.ofHours(24)))
                .createdAt(clock.instant().minus(Duration.ofHours(25)))
                .updatedAt(clock.instant().minus(Duration.ofHours(24)))
                .build();
    }

    @Test
    void sweep_promotes_a_PENDING_ACTIVATION_row_whose_hold_has_elapsed() {
        UUID id = UUID.randomUUID();
        RestaurantPayoutAccount due = pendingActivation(id, clock.instant().minusSeconds(60));
        when(accounts.findActivationHoldsDue(clock.instant())).thenReturn(List.of(due));
        when(accounts.findById(id)).thenReturn(Optional.of(due));
        when(accounts.findByIdForUpdate(id)).thenReturn(Optional.of(due));

        scheduler.sweep();

        ArgumentCaptor<RestaurantPayoutAccount> acc = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts).save(acc.capture());
        assertEquals(PayoutAccountStatus.ACTIVE, acc.getValue().getStatus());
        assertNull(acc.getValue().getHoldUntil());
    }

    @Test
    void sweep_promotes_a_replacement_and_demotes_the_old_ACTIVE_sibling() {
        UUID newId = UUID.randomUUID();
        UUID oldId = UUID.randomUUID();
        RestaurantPayoutAccount replacement = pendingActivation(newId, clock.instant().minusSeconds(60));
        replacement.setReplacesAccountId(oldId);
        RestaurantPayoutAccount oldActive = RestaurantPayoutAccount.builder()
                .id(oldId).restaurantId(RESTAURANT_ID).ownerUserId(OWNER_ID)
                .status(PayoutAccountStatus.ACTIVE).primary(true)
                .bankName("058").bankCode("058").accountLast4("0000")
                .accountName("x").subaccountCode("ACCT_old")
                .createdAt(clock.instant().minus(Duration.ofDays(30)))
                .updatedAt(clock.instant().minus(Duration.ofDays(30)))
                .build();
        when(accounts.findActivationHoldsDue(clock.instant())).thenReturn(List.of(replacement));
        when(accounts.findById(newId)).thenReturn(Optional.of(replacement));
        when(accounts.findByIdForUpdate(newId)).thenReturn(Optional.of(replacement));
        when(accounts.findByIdForUpdate(oldId)).thenReturn(Optional.of(oldActive));

        scheduler.sweep();

        ArgumentCaptor<RestaurantPayoutAccount> saved = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts, times(2)).save(saved.capture());
        RestaurantPayoutAccount siblingSave = saved.getAllValues().get(0);
        RestaurantPayoutAccount newSave = saved.getAllValues().get(1);
        assertEquals(PayoutAccountStatus.REPLACED, siblingSave.getStatus());
        assertFalse(siblingSave.isPrimary());
        assertEquals(PayoutAccountStatus.ACTIVE, newSave.getStatus());
        assertTrue(newSave.isPrimary(), "The replacement inherits the old primary slot");
        verify(outbox, never()).write(eq("payout-ready-changed"), any(), any(), any());
    }

    @Test
    void sweep_finalises_PENDING_REMOVAL_and_emits_ready_false_when_the_restaurant_has_no_other_ACTIVE() {
        UUID id = UUID.randomUUID();
        RestaurantPayoutAccount row = RestaurantPayoutAccount.builder()
                .id(id).restaurantId(RESTAURANT_ID).ownerUserId(OWNER_ID)
                .bankName("058").bankCode("058").accountLast4("6789")
                .accountName("x").subaccountCode("ACCT_gone")
                .status(PayoutAccountStatus.PENDING_REMOVAL).primary(true)
                .holdUntil(clock.instant().minusSeconds(60))
                .createdAt(clock.instant().minus(Duration.ofDays(2)))
                .updatedAt(clock.instant().minus(Duration.ofDays(1)))
                .build();
        when(accounts.findRemovalHoldsDue(clock.instant())).thenReturn(List.of(row));
        when(accounts.findById(id)).thenReturn(Optional.of(row));
        when(accounts.findByIdForUpdate(id)).thenReturn(Optional.of(row));
        when(accounts.existsByRestaurantIdAndStatus(RESTAURANT_ID, PayoutAccountStatus.ACTIVE))
                .thenReturn(false);

        scheduler.sweep();

        ArgumentCaptor<RestaurantPayoutAccount> saved = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts).save(saved.capture());
        assertEquals(PayoutAccountStatus.REMOVED, saved.getValue().getStatus());
        verify(paystack).deactivateSubaccount("ACCT_gone");
        verify(outbox).write(eq("payout-ready-changed"), eq("Restaurant"), eq(RESTAURANT_ID.toString()),
                any(PayoutReadyChangedEvent.class));
    }

    @Test
    void sweep_rejects_PENDING_OWNER_CONFIRMATION_older_than_24h_and_deactivates_Paystack() {
        UUID id = UUID.randomUUID();
        RestaurantPayoutAccount stale = RestaurantPayoutAccount.builder()
                .id(id).restaurantId(RESTAURANT_ID).ownerUserId(OWNER_ID)
                .bankName("058").bankCode("058").accountLast4("6789")
                .accountName("x").subaccountCode("ACCT_stale")
                .status(PayoutAccountStatus.PENDING_OWNER_CONFIRMATION)
                .createdAt(clock.instant().minus(Duration.ofHours(25)))
                .updatedAt(clock.instant().minus(Duration.ofHours(25)))
                .build();
        when(accounts.findStaleUnconfirmed(any())).thenReturn(List.of(stale));
        when(accounts.findById(id)).thenReturn(Optional.of(stale));
        when(accounts.findByIdForUpdate(id)).thenReturn(Optional.of(stale));
        PayoutConfirmation c = PayoutConfirmation.builder()
                .id(UUID.randomUUID()).accountId(id)
                .kind(com.mealmove.payment.model.PayoutConfirmationKind.ADD)
                .codeHash("x").attemptsRemaining((short) 5).resendsUsed((short) 0)
                .status(PayoutConfirmationStatus.OPEN)
                .expiresAt(clock.instant().minus(Duration.ofHours(20)))
                .createdAt(clock.instant().minus(Duration.ofHours(25)))
                .build();
        when(confirmations.findOpenForUpdate(id)).thenReturn(Optional.of(c));

        scheduler.sweep();

        ArgumentCaptor<RestaurantPayoutAccount> saved = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts).save(saved.capture());
        assertEquals(PayoutAccountStatus.REJECTED, saved.getValue().getStatus());
        verify(paystack).deactivateSubaccount("ACCT_stale");

        ArgumentCaptor<NotificationRequestedEvent> notif = ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("User"), eq(OWNER_ID.toString()), notif.capture());
        assertEquals("PAYOUT_CHANGE_REJECTED", notif.getValue().template());
    }

    private static final class ZeroRandom extends SecureRandom {
        @Override public void nextBytes(byte[] bytes) { /* leave zeroes */ }
    }
}
