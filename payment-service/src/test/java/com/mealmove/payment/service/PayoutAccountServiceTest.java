package com.mealmove.payment.service;

import com.mealmove.payment.dto.AddPayoutAccountRequest;
import com.mealmove.payment.dto.PayoutAccountResponse;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.event.PayoutReadyChangedEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.PayoutChangeRequest;
import com.mealmove.payment.model.PayoutChangeStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PayoutChangeRequestRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.repository.RestaurantPayoutLockRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.quality.Strictness;
import org.mockito.junit.jupiter.MockitoSettings;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayoutAccountServiceTest {

    @Mock OwnershipClient ownershipClient;
    @Mock PaystackClient paystack;
    @Mock RestaurantPayoutAccountRepository accounts;
    @Mock PayoutChangeRequestRepository changeRequests;
    @Mock RestaurantPayoutLockRepository locks;
    @Mock OutboxWriter outbox;

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC);
    private final PayoutCodeGenerator codeGenerator = new PayoutCodeGenerator(new FixedRandom(123456));

    private PayoutAccountService service;

    private static final UUID OWNER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID RESTAURANT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String BEARER = "Bearer dev-token";

    @BeforeEach
    void setUp() {
        service = new PayoutAccountService(ownershipClient, paystack, accounts, changeRequests,
                locks, outbox, codeGenerator, clock);
        // @Autowired @Lazy self isn't built outside Spring - wire it to this instance so
        // the self.preflightLocked / self.insertLocked calls fire.
        ReflectionTestUtils.setField(service, "self", service);
        // Default: no accounts exist yet, no primary, under the rate limit.
        when(accounts.countLiveAccounts(any(), any())).thenReturn(0L);
        when(accounts.countSubmissionsSince(any(), any())).thenReturn(0L);
        when(accounts.findByRestaurantIdAndStatusAndPrimaryTrue(any(), any()))
                .thenReturn(Optional.empty());
    }

    @Test
    void name_match_marks_ACTIVE_primary_and_emits_payout_ready_changed() {
        when(paystack.resolveAccount("058", "0123456789"))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "SHUAIBU ABDULLAHI"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_live_1", "0123456789", "058", true));

        PayoutAccountResponse resp = service.submit(OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString()));

        assertEquals(PayoutAccountStatus.ACTIVE, resp.status());
        assertTrue(resp.primary());
        assertEquals("6789", resp.accountLast4());
        assertEquals("SHUAIBU ABDULLAHI", resp.accountName());

        verify(ownershipClient).requireOwner(RESTAURANT_ID, BEARER);
        // preflight + insert each take the lock once, so the lock is acquired twice total.
        verify(locks, times(2)).ensureRow(RESTAURANT_ID);
        verify(locks, times(2)).lock(RESTAURANT_ID);
        verify(accounts).save(any(RestaurantPayoutAccount.class));
        verify(outbox).write(eq("payout-ready-changed"), eq("Restaurant"), eq(RESTAURANT_ID.toString()),
                any(PayoutReadyChangedEvent.class));
        verify(outbox, never()).write(eq("notification-requested"), any(), any(), any());
        verify(changeRequests, never()).save(any(PayoutChangeRequest.class));
    }

    @Test
    void name_mismatch_marks_PENDING_opens_review_and_emits_owner_notification() {
        when(paystack.resolveAccount("058", "0123456789"))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "JOHN DOE"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_live_2", "0123456789", "058", true));

        PayoutAccountResponse resp = service.submit(OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString()));

        assertEquals(PayoutAccountStatus.PENDING_ADMIN_REVIEW, resp.status());
        assertFalse(resp.primary());

        ArgumentCaptor<PayoutChangeRequest> reqCaptor = ArgumentCaptor.forClass(PayoutChangeRequest.class);
        verify(changeRequests).save(reqCaptor.capture());
        PayoutChangeRequest req = reqCaptor.getValue();
        assertEquals(PayoutChangeStatus.OPEN, req.getStatus());
        assertEquals((short) 5, req.getAttemptsRemaining());
        assertEquals(clock.instant().plusSeconds(1800), req.getExpiresAt());
        assertEquals(PayoutCodeGenerator.sha256("123456"), req.getCodeHash());

        verify(outbox).write(eq("notification-requested"), eq("User"), eq(OWNER_ID.toString()),
                any(NotificationRequestedEvent.class));
        verify(outbox, never()).write(eq("payout-ready-changed"), any(), any(), any());
    }

    @Test
    void notification_carries_code_fullName_and_bank_details_but_never_the_account_number() {
        when(paystack.resolveAccount(anyString(), anyString()))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "JOHN DOE"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_live_x", "0123456789", "058", true));

        service.submit(OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString()));

        ArgumentCaptor<NotificationRequestedEvent> ev = ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("User"), anyString(), ev.capture());
        NotificationRequestedEvent event = ev.getValue();
        assertEquals("PAYOUT_CHANGE_REQUESTED", event.template());
        assertEquals("Abdullahi Shuaibu", event.params().get("fullName"));
        assertEquals("123456", event.params().get("code"));
        assertEquals("6789", event.params().get("accountLast4"));
        assertFalse(event.params().containsValue("0123456789"),
                "Full account number must never appear in a notification");
    }

    @Test
    void preflight_cap_rejects_before_any_paystack_call() {
        when(accounts.countLiveAccounts(eq(RESTAURANT_ID), any())).thenReturn(2L);

        ApiException ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString())));

        assertEquals("PAYOUT_ACCOUNTS_LIMIT", ex.getCode());
        assertEquals(409, ex.getStatus().value());
        verify(locks).lock(RESTAURANT_ID);
        verifyNoInteractions(paystack);
        verify(accounts, never()).save(any(RestaurantPayoutAccount.class));
    }

    @Test
    void rate_limit_rejects_with_429_before_any_paystack_call() {
        when(accounts.countSubmissionsSince(eq(RESTAURANT_ID), any())).thenReturn(5L);

        ApiException ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString())));

        assertEquals("PAYOUT_SUBMISSION_LIMIT", ex.getCode());
        assertEquals(429, ex.getStatus().value());
        verify(locks).lock(RESTAURANT_ID);
        verifyNoInteractions(paystack);
        verify(accounts, never()).save(any(RestaurantPayoutAccount.class));
    }

    @Test
    void rate_limit_window_is_a_rolling_24h_measured_from_now() {
        service = new PayoutAccountService(ownershipClient, paystack, accounts, changeRequests,
                locks, outbox, codeGenerator, clock);
        ReflectionTestUtils.setField(service, "self", service);
        when(accounts.countLiveAccounts(any(), any())).thenReturn(0L);
        when(accounts.countSubmissionsSince(any(), any())).thenReturn(4L); // within limit
        when(paystack.resolveAccount(anyString(), anyString()))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "SHUAIBU ABDULLAHI"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_live_1", "0123456789", "058", true));

        service.submit(OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString()));

        ArgumentCaptor<Instant> sinceCaptor = ArgumentCaptor.forClass(Instant.class);
        verify(accounts).countSubmissionsSince(eq(RESTAURANT_ID), sinceCaptor.capture());
        assertEquals(clock.instant().minusSeconds(86_400), sinceCaptor.getValue());
    }

    @Test
    void cap_race_detects_race_at_insert_and_deactivates_the_subaccount() {
        // Early check sees 1; between our Paystack calls another owner session committed
        // another PENDING row, so the inside-lock recount sees 2 and rejects. The subaccount
        // we already created must be deactivated on Paystack.
        when(accounts.countLiveAccounts(eq(RESTAURANT_ID), any()))
                .thenReturn(1L)   // early check: ok
                .thenReturn(2L);  // under the lock: raced, cap exceeded
        when(paystack.resolveAccount(anyString(), anyString()))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "SHUAIBU ABDULLAHI"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_raced", "0123456789", "058", true));

        ApiException ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString())));

        assertEquals("PAYOUT_ACCOUNTS_LIMIT", ex.getCode());
        verify(accounts, never()).save(any(RestaurantPayoutAccount.class));
        verify(paystack).deactivateSubaccount("ACCT_raced");
        verify(outbox, never()).write(anyString(), any(), any(), any());
    }

    @Test
    void stale_token_without_full_name_claim_is_401() {
        ApiException ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "   ", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString())));

        assertEquals("STALE_TOKEN", ex.getCode());
        assertEquals(401, ex.getStatus().value());
        verifyNoInteractions(ownershipClient, paystack, accounts);
    }

    @Test
    void not_owner_is_rejected_before_any_paystack_or_db_call() {
        doThrow(ApiException.forbidden("NOT_OWNER", "You are not the OWNER"))
                .when(ownershipClient).requireOwner(RESTAURANT_ID, BEARER);

        ApiException ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString())));

        assertEquals("NOT_OWNER", ex.getCode());
        verifyNoInteractions(paystack);
        verify(accounts, never()).save(any(RestaurantPayoutAccount.class));
    }

    @Test
    void subaccount_business_name_is_MM_prefix_restaurantId_first8_plus_account_name() {
        when(paystack.resolveAccount(anyString(), anyString()))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "SHUAIBU ABDULLAHI"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_live_1", "0123456789", "058", true));

        service.submit(OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString()));

        ArgumentCaptor<PaystackClient.SubaccountCreateRequest> c =
                ArgumentCaptor.forClass(PaystackClient.SubaccountCreateRequest.class);
        verify(paystack).createSubaccount(c.capture());
        assertEquals("MM-22222222 SHUAIBU ABDULLAHI", c.getValue().business_name());
    }

    @Test
    void second_matched_account_is_NOT_primary_when_one_already_exists() {
        RestaurantPayoutAccount existing = RestaurantPayoutAccount.builder()
                .id(UUID.randomUUID()).restaurantId(RESTAURANT_ID).primary(true)
                .status(PayoutAccountStatus.ACTIVE).build();
        when(accounts.findByRestaurantIdAndStatusAndPrimaryTrue(RESTAURANT_ID, PayoutAccountStatus.ACTIVE))
                .thenReturn(Optional.of(existing));
        when(accounts.countLiveAccounts(eq(RESTAURANT_ID), any())).thenReturn(1L);
        when(paystack.resolveAccount(anyString(), anyString()))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "SHUAIBU ABDULLAHI"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_live_2nd", "0123456789", "058", true));

        PayoutAccountResponse resp = service.submit(OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString()));

        assertEquals(PayoutAccountStatus.ACTIVE, resp.status());
        assertFalse(resp.primary(), "Second ACTIVE account must not auto-promote to primary");
        verify(outbox, never()).write(eq("payout-ready-changed"), any(), any(), any());
    }

    private static final class FixedRandom extends SecureRandom {
        private final int value;
        FixedRandom(int value) { this.value = value; }
        @Override public int nextInt(int bound) { return value; }
    }
}
