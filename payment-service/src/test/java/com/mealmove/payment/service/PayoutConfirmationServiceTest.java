package com.mealmove.payment.service;

import com.mealmove.payment.config.PayoutProperties;
import com.mealmove.payment.dto.ConfirmPayoutRequest;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.event.PayoutReadyChangedEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.PayoutAdminReview;
import com.mealmove.payment.model.PayoutConfirmation;
import com.mealmove.payment.model.PayoutConfirmationKind;
import com.mealmove.payment.model.PayoutConfirmationStatus;
import com.mealmove.payment.model.PayoutHoldCancelToken;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PayoutAdminReviewRepository;
import com.mealmove.payment.repository.PayoutConfirmationRepository;
import com.mealmove.payment.repository.PayoutHoldCancelTokenRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.repository.RestaurantPayoutLockRepository;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayoutConfirmationServiceTest {

    @Mock OwnershipClient ownershipClient;
    @Mock PaystackClient paystack;
    @Mock RestaurantPayoutAccountRepository accounts;
    @Mock PayoutConfirmationRepository confirmations;
    @Mock PayoutAdminReviewRepository reviews;
    @Mock PayoutHoldCancelTokenRepository tokens;
    @Mock RestaurantPayoutLockRepository locks;
    @Mock OutboxWriter outbox;

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC);
    private final PayoutCodeGenerator codeGenerator = new PayoutCodeGenerator(new FixedRandom(123456));
    private final PayoutTokenGenerator tokenGenerator = new PayoutTokenGenerator(new ZeroRandom());
    private final PayoutProperties props = new PayoutProperties(
            "https://app.mealmove.dev", 60_000, java.time.Duration.ofHours(24));
    private PayoutLifecycleService lifecycle;
    private PayoutConfirmationService service;

    private static final UUID ACCOUNT_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID OWNER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID RESTAURANT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String BEARER = "Bearer dev-token";
    private static final String RIGHT_HASH = PayoutCodeGenerator.sha256("123456");

    @BeforeEach
    void setUp() {
        lifecycle = new PayoutLifecycleService(accounts, tokens, tokenGenerator, outbox, props, clock);
        service = new PayoutConfirmationService(ownershipClient, paystack, accounts, confirmations,
                reviews, tokens, locks, lifecycle, codeGenerator, outbox, clock);
        ReflectionTestUtils.setField(service, "self", service);
        when(accounts.existsByRestaurantIdAndStatus(any(), any())).thenReturn(false);
    }

    private RestaurantPayoutAccount pendingAccount(String reason) {
        return RestaurantPayoutAccount.builder()
                .id(ACCOUNT_ID).restaurantId(RESTAURANT_ID).ownerUserId(OWNER_ID)
                .bankName("058").bankCode("058").accountLast4("6789")
                .accountName("SHUAIBU ABDULLAHI").subaccountCode("ACCT_pending")
                .status(PayoutAccountStatus.PENDING_OWNER_CONFIRMATION)
                .ownerSubmittedReason(reason)
                .createdAt(clock.instant().minusSeconds(60))
                .updatedAt(clock.instant().minusSeconds(60))
                .build();
    }

    private PayoutConfirmation openAdd() {
        return PayoutConfirmation.builder()
                .id(UUID.randomUUID()).accountId(ACCOUNT_ID)
                .kind(PayoutConfirmationKind.ADD)
                .codeHash(RIGHT_HASH)
                .attemptsRemaining((short) 5).resendsUsed((short) 0)
                .status(PayoutConfirmationStatus.OPEN)
                .expiresAt(clock.instant().plusSeconds(1800))
                .createdAt(clock.instant().minusSeconds(60))
                .build();
    }

    @Test
    void confirm_match_first_account_goes_straight_to_ACTIVE_primary_and_emits_ready_true() {
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(pendingAccount(null)));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(pendingAccount(null)));
        when(confirmations.findOpenForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(openAdd()));
        when(accounts.existsByRestaurantIdAndStatus(RESTAURANT_ID, PayoutAccountStatus.ACTIVE))
                .thenReturn(false);

        service.confirm(OWNER_ID, "Abdullahi Shuaibu", BEARER, ACCOUNT_ID,
                new ConfirmPayoutRequest("123456"));

        ArgumentCaptor<RestaurantPayoutAccount> acc = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts, atLeastOnce()).save(acc.capture());
        RestaurantPayoutAccount saved = acc.getAllValues().get(acc.getAllValues().size() - 1);
        assertEquals(PayoutAccountStatus.ACTIVE, saved.getStatus());
        assertTrue(saved.isPrimary());
        verify(outbox).write(eq("payout-ready-changed"), eq("Restaurant"), eq(RESTAURANT_ID.toString()),
                any(PayoutReadyChangedEvent.class));
    }

    @Test
    void confirm_match_second_account_starts_24h_hold_with_cancel_url() {
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(pendingAccount(null)));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(pendingAccount(null)));
        when(confirmations.findOpenForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(openAdd()));
        when(accounts.existsByRestaurantIdAndStatus(RESTAURANT_ID, PayoutAccountStatus.ACTIVE))
                .thenReturn(true);

        service.confirm(OWNER_ID, "Abdullahi Shuaibu", BEARER, ACCOUNT_ID,
                new ConfirmPayoutRequest("123456"));

        ArgumentCaptor<RestaurantPayoutAccount> acc = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts, atLeastOnce()).save(acc.capture());
        RestaurantPayoutAccount saved = acc.getAllValues().get(acc.getAllValues().size() - 1);
        assertEquals(PayoutAccountStatus.PENDING_ACTIVATION, saved.getStatus());
        assertEquals(clock.instant().plusSeconds(86_400), saved.getHoldUntil());

        verify(tokens).save(any(PayoutHoldCancelToken.class));

        ArgumentCaptor<NotificationRequestedEvent> ev = ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox, atLeastOnce()).write(eq("notification-requested"), eq("User"), anyString(), ev.capture());
        NotificationRequestedEvent hold = ev.getAllValues().stream()
                .filter(e -> "PAYOUT_HOLD_STARTED".equals(e.template())).findFirst().orElseThrow();
        assertEquals(Set.of("IN_APP", "EMAIL", "SMS"), hold.channels());
        assertTrue(hold.params().get("cancelUrl").startsWith("https://app.mealmove.dev/payouts/cancel-hold/"));
        verify(outbox, never()).write(eq("payout-ready-changed"), any(), any(), any());
    }

    @Test
    void confirm_mismatch_goes_to_PENDING_ADMIN_REVIEW_and_opens_the_review_row() {
        RestaurantPayoutAccount mismatch = pendingAccount("maiden name on bank");
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(mismatch));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(mismatch));
        when(confirmations.findOpenForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(openAdd()));

        service.confirm(OWNER_ID, "Abdullahi Shuaibu", BEARER, ACCOUNT_ID,
                new ConfirmPayoutRequest("123456"));

        ArgumentCaptor<RestaurantPayoutAccount> acc = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts).save(acc.capture());
        assertEquals(PayoutAccountStatus.PENDING_ADMIN_REVIEW, acc.getValue().getStatus());
        assertEquals(clock.instant(), acc.getValue().getConfirmedAt());

        verify(reviews).save(any(PayoutAdminReview.class));

        ArgumentCaptor<NotificationRequestedEvent> ev = ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("Restaurant"), eq(RESTAURANT_ID.toString()), ev.capture());
        assertEquals("ADMIN_PAYOUT_REVIEW_OPEN", ev.getValue().template());
        assertFalse(ev.getValue().params().containsKey("code"));
    }

    @Test
    void confirm_wrong_code_decrements_and_422() {
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(pendingAccount(null)));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(pendingAccount(null)));
        when(confirmations.findOpenForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(openAdd()));

        ApiException ex = assertThrows(ApiException.class, () -> service.confirm(
                OWNER_ID, "Abdullahi Shuaibu", BEARER, ACCOUNT_ID,
                new ConfirmPayoutRequest("999999")));
        assertEquals("WRONG_CODE", ex.getCode());
        ArgumentCaptor<PayoutConfirmation> c = ArgumentCaptor.forClass(PayoutConfirmation.class);
        verify(confirmations).save(c.capture());
        assertEquals((short) 4, c.getValue().getAttemptsRemaining());
        assertEquals(PayoutConfirmationStatus.OPEN, c.getValue().getStatus());
    }

    @Test
    void confirm_wrong_code_fifth_time_rejects_the_account_and_deactivates_Paystack() {
        PayoutConfirmation c = openAdd();
        c.setAttemptsRemaining((short) 1);
        RestaurantPayoutAccount a = pendingAccount(null);
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(a));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(a));
        when(confirmations.findOpenForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(c));

        ApiException ex = assertThrows(ApiException.class, () -> service.confirm(
                OWNER_ID, "Abdullahi Shuaibu", BEARER, ACCOUNT_ID,
                new ConfirmPayoutRequest("999999")));
        assertEquals("CONFIRMATION_EXPIRED", ex.getCode());
        verify(paystack).deactivateSubaccount("ACCT_pending");
        ArgumentCaptor<RestaurantPayoutAccount> ac = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts).save(ac.capture());
        assertEquals(PayoutAccountStatus.REJECTED, ac.getValue().getStatus());
    }

    @Test
    void confirm_expired_code_rejects_the_account() {
        PayoutConfirmation c = openAdd();
        c.setExpiresAt(clock.instant().minusSeconds(1));
        RestaurantPayoutAccount a = pendingAccount(null);
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(a));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(a));
        when(confirmations.findOpenForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(c));

        ApiException ex = assertThrows(ApiException.class, () -> service.confirm(
                OWNER_ID, "Abdullahi Shuaibu", BEARER, ACCOUNT_ID,
                new ConfirmPayoutRequest("123456")));
        assertEquals("CONFIRMATION_EXPIRED", ex.getCode());
        verify(paystack).deactivateSubaccount("ACCT_pending");
    }

    @Test
    void resend_rotates_code_resets_attempts_and_bumps_counter() {
        PayoutConfirmation c = openAdd();
        c.setAttemptsRemaining((short) 2);
        c.setResendsUsed((short) 1);
        RestaurantPayoutAccount acc = pendingAccount(null);
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(acc));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(acc));
        when(confirmations.findByAccountIdOrderByCreatedAtDesc(ACCOUNT_ID))
                .thenReturn(java.util.List.of(c));

        service.resendCode(OWNER_ID, "Abdullahi Shuaibu", BEARER, ACCOUNT_ID);

        ArgumentCaptor<PayoutConfirmation> saved = ArgumentCaptor.forClass(PayoutConfirmation.class);
        verify(confirmations).save(saved.capture());
        assertEquals((short) 5, saved.getValue().getAttemptsRemaining());
        assertEquals((short) 2, saved.getValue().getResendsUsed());
        assertEquals(clock.instant().plusSeconds(1800), saved.getValue().getExpiresAt());
        assertEquals(PayoutConfirmationStatus.OPEN, saved.getValue().getStatus());

        ArgumentCaptor<NotificationRequestedEvent> ev = ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("User"), eq(OWNER_ID.toString()), ev.capture());
        assertEquals("PAYOUT_CONFIRM_CODE", ev.getValue().template());
        assertEquals(Set.of("SMS"), ev.getValue().channels());
    }

    @Test
    void resend_blocked_after_three_prior_sends() {
        PayoutConfirmation c = openAdd();
        c.setResendsUsed((short) 3);
        RestaurantPayoutAccount acc = pendingAccount(null);
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(acc));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(acc));
        when(confirmations.findByAccountIdOrderByCreatedAtDesc(ACCOUNT_ID))
                .thenReturn(java.util.List.of(c));

        ApiException ex = assertThrows(ApiException.class, () -> service.resendCode(
                OWNER_ID, "Abdullahi Shuaibu", BEARER, ACCOUNT_ID));
        assertEquals("RESEND_LIMIT", ex.getCode());
        assertEquals(429, ex.getStatus().value());
    }

    @Test
    void resend_works_within_24h_of_expiry_but_not_after() {
        PayoutConfirmation c = openAdd();
        c.setStatus(PayoutConfirmationStatus.EXPIRED);
        c.setExpiresAt(clock.instant().minusSeconds(3600)); // 1h ago - within 24h
        RestaurantPayoutAccount acc = pendingAccount(null);
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(acc));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(acc));
        when(confirmations.findByAccountIdOrderByCreatedAtDesc(ACCOUNT_ID))
                .thenReturn(java.util.List.of(c));

        service.resendCode(OWNER_ID, "Abdullahi Shuaibu", BEARER, ACCOUNT_ID);
        verify(confirmations).save(any(PayoutConfirmation.class));

        // Now past 24h.
        c.setStatus(PayoutConfirmationStatus.EXPIRED);
        c.setExpiresAt(clock.instant().minus(java.time.Duration.ofHours(25)));
        clearInvocations(confirmations);
        when(confirmations.findByAccountIdOrderByCreatedAtDesc(ACCOUNT_ID))
                .thenReturn(java.util.List.of(c));

        ApiException ex = assertThrows(ApiException.class, () -> service.resendCode(
                OWNER_ID, "Abdullahi Shuaibu", BEARER, ACCOUNT_ID));
        assertEquals("CANNOT_RESEND", ex.getCode());
    }

    @Test
    void resend_rejected_when_the_scheduler_has_already_marked_the_account_REJECTED() {
        PayoutConfirmation c = openAdd();
        c.setResendsUsed((short) 0);
        RestaurantPayoutAccount acc = pendingAccount(null);
        acc.setStatus(PayoutAccountStatus.REJECTED); // scheduler-stale rejection
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(acc));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(acc));
        when(confirmations.findByAccountIdOrderByCreatedAtDesc(ACCOUNT_ID))
                .thenReturn(java.util.List.of(c));

        ApiException ex = assertThrows(ApiException.class, () -> service.resendCode(
                OWNER_ID, "Abdullahi Shuaibu", BEARER, ACCOUNT_ID));
        assertEquals("CANNOT_RESEND", ex.getCode());
        verify(confirmations, never()).save(any(PayoutConfirmation.class));
    }

    @Test
    void cancel_hold_by_owner_during_PENDING_ACTIVATION_cancels_and_deactivates_Paystack() {
        RestaurantPayoutAccount a = pendingAccount(null);
        a.setStatus(PayoutAccountStatus.PENDING_ACTIVATION);
        a.setHoldUntil(clock.instant().plusSeconds(3600));
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(a));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(a));

        service.cancelHoldByOwner(BEARER, ACCOUNT_ID);

        ArgumentCaptor<RestaurantPayoutAccount> ac = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts).save(ac.capture());
        assertEquals(PayoutAccountStatus.CANCELLED, ac.getValue().getStatus());
        verify(paystack).deactivateSubaccount("ACCT_pending");
    }

    @Test
    void cancel_hold_by_token_valid_token_cancels_the_hold() {
        RestaurantPayoutAccount a = pendingAccount(null);
        a.setStatus(PayoutAccountStatus.PENDING_ACTIVATION);
        a.setHoldUntil(clock.instant().plusSeconds(3600));
        String raw = "test-token";
        String hash = PayoutCodeGenerator.sha256(raw);
        PayoutHoldCancelToken tk = PayoutHoldCancelToken.builder()
                .accountId(ACCOUNT_ID).tokenHash(hash)
                .expiresAt(clock.instant().plusSeconds(3600))
                .createdAt(clock.instant().minusSeconds(60))
                .build();
        when(tokens.findByTokenHash(hash)).thenReturn(Optional.of(tk));
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(a));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(a));

        service.cancelHoldByToken(raw);

        ArgumentCaptor<RestaurantPayoutAccount> ac = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts).save(ac.capture());
        assertEquals(PayoutAccountStatus.CANCELLED, ac.getValue().getStatus());
    }

    @Test
    void cancel_and_a_later_scheduler_promotion_cannot_both_apply() {
        // Scenario: owner clicks "This wasn't me" first; the account moves to CANCELLED.
        // When the scheduler's batch - which earlier observed the account as PENDING_ACTIVATION
        // past hold_until - later takes the account's FOR UPDATE row, its status recheck
        // inside the restaurant lock sees CANCELLED and the promotion is a no-op.
        //
        // We run the two operations in sequence on a shared account instance (Mockito is
        // single-threaded); the mutation from cancel is visible to the scheduler's reload,
        // which is the real-DB equivalent of serialising on the account's FOR UPDATE row.
        RestaurantPayoutAccount a = pendingAccount(null);
        a.setStatus(PayoutAccountStatus.PENDING_ACTIVATION);
        a.setHoldUntil(clock.instant().minusSeconds(60));
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(a));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(a));

        service.cancelHoldByOwner(BEARER, ACCOUNT_ID);
        assertEquals(PayoutAccountStatus.CANCELLED, a.getStatus());

        // Now simulate the scheduler's later promotion attempt against the same account.
        com.mealmove.payment.scheduler.PayoutHoldScheduler scheduler =
                new com.mealmove.payment.scheduler.PayoutHoldScheduler(accounts, confirmations,
                        locks, lifecycle, paystack, outbox, props, clock);
        org.springframework.test.util.ReflectionTestUtils.setField(scheduler, "self", scheduler);
        when(accounts.findActivationHoldsDue(any())).thenReturn(java.util.List.of(a));
        clearInvocations(accounts);
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(a));
        when(accounts.findActivationHoldsDue(any())).thenReturn(java.util.List.of(a));

        scheduler.sweep();

        // No second save: the status recheck under the restaurant lock bailed out.
        verify(accounts, never()).save(any(RestaurantPayoutAccount.class));
        assertEquals(PayoutAccountStatus.CANCELLED, a.getStatus(),
                "The scheduler must not overwrite a cancelled account");
    }

    @Test
    void cancel_hold_by_token_rejects_expired_or_consumed_tokens() {
        String raw = "old";
        String hash = PayoutCodeGenerator.sha256(raw);
        PayoutHoldCancelToken tk = PayoutHoldCancelToken.builder()
                .accountId(ACCOUNT_ID).tokenHash(hash)
                .expiresAt(clock.instant().minusSeconds(1))
                .createdAt(clock.instant().minusSeconds(3600))
                .build();
        when(tokens.findByTokenHash(hash)).thenReturn(Optional.of(tk));
        // Peek the account so the lock order can resolve restaurantId before the expiry check.
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(pendingAccount(null)));

        ApiException ex = assertThrows(ApiException.class, () -> service.cancelHoldByToken(raw));
        assertEquals("CANCEL_TOKEN_INVALID", ex.getCode());
        verify(accounts, never()).save(any(RestaurantPayoutAccount.class));
    }

    private static final class FixedRandom extends SecureRandom {
        private final int value;
        FixedRandom(int value) { this.value = value; }
        @Override public int nextInt(int bound) { return value; }
    }

    private static final class ZeroRandom extends SecureRandom {
        @Override public void nextBytes(byte[] bytes) { /* leave zeroes */ }
    }
}
