package com.mealmove.payment.service;

import com.mealmove.payment.config.PayoutProperties;
import com.mealmove.payment.dto.ApproveReviewRequest;
import com.mealmove.payment.dto.PayoutAdminReviewResponse;
import com.mealmove.payment.dto.RejectReviewRequest;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.event.PayoutReadyChangedEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.PayoutAdminReview;
import com.mealmove.payment.model.PayoutAdminReviewStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PayoutAdminReviewRepository;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdminPayoutServiceTest {

    @Mock PayoutAdminReviewRepository reviews;
    @Mock RestaurantPayoutAccountRepository accounts;
    @Mock PayoutHoldCancelTokenRepository tokens;
    @Mock RestaurantPayoutLockRepository locks;
    @Mock PaystackClient paystack;
    @Mock OutboxWriter outbox;

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC);
    private final PayoutTokenGenerator tokenGenerator = new PayoutTokenGenerator(new ZeroRandom());
    private final PayoutProperties props = new PayoutProperties(
            "https://app.mealmove.dev", 60_000, java.time.Duration.ofHours(24));
    private PayoutLifecycleService lifecycle;
    private AdminPayoutService service;

    private static final UUID ADMIN_ID = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000000");
    private static final UUID OWNER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID RESTAURANT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID ACCOUNT_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID REVIEW_ID = UUID.fromString("44444444-4444-4444-4444-444444444444");

    @BeforeEach
    void setUp() {
        lifecycle = new PayoutLifecycleService(accounts, tokens, tokenGenerator, outbox, props, clock);
        service = new AdminPayoutService(reviews, accounts, locks, lifecycle, paystack, outbox, clock);
        ReflectionTestUtils.setField(service, "self", service);
    }

    private PayoutAdminReview openReview() {
        return PayoutAdminReview.builder()
                .id(REVIEW_ID).accountId(ACCOUNT_ID).ownerReason("maiden name")
                .status(PayoutAdminReviewStatus.OPEN)
                .createdAt(clock.instant().minusSeconds(60))
                .build();
    }

    private RestaurantPayoutAccount underReview() {
        return RestaurantPayoutAccount.builder()
                .id(ACCOUNT_ID).restaurantId(RESTAURANT_ID).ownerUserId(OWNER_ID)
                .bankName("058").bankCode("058").accountLast4("6789")
                .accountName("JOHN DOE").subaccountCode("ACCT_review")
                .status(PayoutAccountStatus.PENDING_ADMIN_REVIEW)
                .ownerSubmittedReason("maiden name")
                .createdAt(clock.instant().minusSeconds(3600))
                .updatedAt(clock.instant().minusSeconds(3600))
                .build();
    }

    @Test
    void approve_first_account_goes_ACTIVE_and_emits_payout_ready_changed() {
        when(reviews.findById(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(reviews.findByIdForUpdate(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));
        when(accounts.existsByRestaurantIdAndStatus(RESTAURANT_ID, PayoutAccountStatus.ACTIVE))
                .thenReturn(false);

        PayoutAdminReviewResponse resp = service.approve(ADMIN_ID, REVIEW_ID,
                new ApproveReviewRequest("called owner; verified identity"));

        assertEquals(PayoutAdminReviewStatus.APPROVED, resp.status());
        assertEquals(ADMIN_ID, resp.decidedBy());

        ArgumentCaptor<RestaurantPayoutAccount> acc = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts).save(acc.capture());
        assertEquals(PayoutAccountStatus.ACTIVE, acc.getValue().getStatus());
        assertTrue(acc.getValue().isPrimary());
        verify(outbox).write(eq("payout-ready-changed"), eq("Restaurant"), eq(RESTAURANT_ID.toString()),
                any(PayoutReadyChangedEvent.class));
    }

    @Test
    void approve_second_account_starts_hold_rather_than_activating() {
        when(reviews.findById(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(reviews.findByIdForUpdate(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));
        when(accounts.existsByRestaurantIdAndStatus(RESTAURANT_ID, PayoutAccountStatus.ACTIVE))
                .thenReturn(true);

        service.approve(ADMIN_ID, REVIEW_ID, new ApproveReviewRequest(null));

        ArgumentCaptor<RestaurantPayoutAccount> acc = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts).save(acc.capture());
        assertEquals(PayoutAccountStatus.PENDING_ACTIVATION, acc.getValue().getStatus());
        assertEquals(clock.instant().plusSeconds(86_400), acc.getValue().getHoldUntil());
        verify(outbox, never()).write(eq("payout-ready-changed"), any(), any(), any());
    }

    @Test
    void reject_marks_account_REJECTED_notifies_owner_and_deactivates_the_subaccount() {
        when(reviews.findById(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(reviews.findByIdForUpdate(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));

        service.reject(ADMIN_ID, REVIEW_ID, new RejectReviewRequest("Name did not match verified ID"));

        ArgumentCaptor<RestaurantPayoutAccount> acc = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts).save(acc.capture());
        assertEquals(PayoutAccountStatus.REJECTED, acc.getValue().getStatus());

        ArgumentCaptor<NotificationRequestedEvent> notif = ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("User"), eq(OWNER_ID.toString()), notif.capture());
        assertEquals("PAYOUT_CHANGE_REJECTED", notif.getValue().template());
        assertEquals("Name did not match verified ID", notif.getValue().params().get("reason"));

        verify(paystack).deactivateSubaccount("ACCT_review");
    }

    @Test
    void approve_already_decided_review_rejects_409() {
        PayoutAdminReview r = openReview();
        r.setStatus(PayoutAdminReviewStatus.APPROVED);
        when(reviews.findById(REVIEW_ID)).thenReturn(Optional.of(r));
        when(reviews.findByIdForUpdate(REVIEW_ID)).thenReturn(Optional.of(r));
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));

        ApiException ex = assertThrows(ApiException.class, () -> service.approve(
                ADMIN_ID, REVIEW_ID, new ApproveReviewRequest(null)));
        assertEquals("REVIEW_NOT_OPEN", ex.getCode());
        assertEquals(409, ex.getStatus().value());
    }

    @Test
    void approve_missing_review_404() {
        when(reviews.findById(REVIEW_ID)).thenReturn(Optional.empty());

        ApiException ex = assertThrows(ApiException.class, () -> service.approve(
                ADMIN_ID, REVIEW_ID, new ApproveReviewRequest(null)));
        assertEquals("REVIEW_NOT_FOUND", ex.getCode());
        assertEquals(404, ex.getStatus().value());
    }

    @Test
    void reject_still_decides_the_review_when_paystack_deactivation_fails() {
        when(reviews.findById(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(reviews.findByIdForUpdate(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));
        doThrow(new RuntimeException("paystack 503")).when(paystack).deactivateSubaccount(anyString());

        PayoutAdminReviewResponse resp = service.reject(ADMIN_ID, REVIEW_ID,
                new RejectReviewRequest("No"));
        assertEquals(PayoutAdminReviewStatus.REJECTED, resp.status());
    }

    @Test
    void approve_returns_403_SELF_REVIEW_FORBIDDEN_when_admin_owns_the_account() {
        when(reviews.findById(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(reviews.findByIdForUpdate(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));

        // Admin is the account's owner.
        ApiException ex = assertThrows(ApiException.class, () -> service.approve(
                OWNER_ID, REVIEW_ID, new ApproveReviewRequest("called myself")));
        assertEquals("SELF_REVIEW_FORBIDDEN", ex.getCode());
        assertEquals(403, ex.getStatus().value());

        // No mutations happen.
        verify(accounts, never()).save(any(RestaurantPayoutAccount.class));
        verify(reviews, never()).save(any(PayoutAdminReview.class));
        verifyNoInteractions(paystack);
    }

    @Test
    void reject_returns_403_SELF_REVIEW_FORBIDDEN_when_admin_owns_the_account() {
        when(reviews.findById(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(reviews.findByIdForUpdate(REVIEW_ID)).thenReturn(Optional.of(openReview()));
        when(accounts.findById(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));
        when(accounts.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(underReview()));

        ApiException ex = assertThrows(ApiException.class, () -> service.reject(
                OWNER_ID, REVIEW_ID, new RejectReviewRequest("just testing")));
        assertEquals("SELF_REVIEW_FORBIDDEN", ex.getCode());
        assertEquals(403, ex.getStatus().value());

        verify(accounts, never()).save(any(RestaurantPayoutAccount.class));
        verify(reviews, never()).save(any(PayoutAdminReview.class));
        verifyNoInteractions(paystack);
    }

    private static final class ZeroRandom extends SecureRandom {
        @Override public void nextBytes(byte[] bytes) { /* leave zeroes */ }
    }
}
