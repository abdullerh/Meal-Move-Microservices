package com.mealmove.payment.service;

import com.mealmove.payment.dto.AddPayoutAccountRequest;
import com.mealmove.payment.dto.PayoutAccountResponse;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.PayoutConfirmation;
import com.mealmove.payment.model.PayoutConfirmationKind;
import com.mealmove.payment.model.PayoutConfirmationStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PayoutConfirmationRepository;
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
class PayoutAccountServiceTest {

    @Mock OwnershipClient ownershipClient;
    @Mock PaystackClient paystack;
    @Mock RestaurantPayoutAccountRepository accounts;
    @Mock PayoutConfirmationRepository confirmations;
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
        service = new PayoutAccountService(ownershipClient, paystack, accounts, confirmations,
                locks, outbox, codeGenerator, clock);
        // @Autowired @Lazy self isn't built outside Spring - wire it to this instance so the
        // self.preflightLocked / self.insertLocked calls fire.
        ReflectionTestUtils.setField(service, "self", service);
        when(accounts.countLiveAccounts(any(), any())).thenReturn(0L);
        when(accounts.countSubmissionsSince(any(), any())).thenReturn(0L);
    }

    @Test
    void submit_name_match_creates_PENDING_OWNER_CONFIRMATION_and_sends_SMS_only_code() {
        when(paystack.resolveAccount("058", "0123456789"))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "SHUAIBU ABDULLAHI"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_live_1", "0123456789", "058", true));

        PayoutAccountResponse resp = service.submit(OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString(),
                        null, null));

        assertEquals(PayoutAccountStatus.PENDING_OWNER_CONFIRMATION, resp.status());
        assertFalse(resp.primary());
        assertEquals("6789", resp.accountLast4());

        // Account saved and confirmation opened.
        verify(accounts).save(any(RestaurantPayoutAccount.class));
        ArgumentCaptor<PayoutConfirmation> c = ArgumentCaptor.forClass(PayoutConfirmation.class);
        verify(confirmations).save(c.capture());
        PayoutConfirmation conf = c.getValue();
        assertEquals(PayoutConfirmationKind.ADD, conf.getKind());
        assertEquals(PayoutConfirmationStatus.OPEN, conf.getStatus());
        assertEquals((short) 5, conf.getAttemptsRemaining());
        assertEquals((short) 0, conf.getResendsUsed());
        assertEquals(clock.instant().plusSeconds(1800), conf.getExpiresAt());
        assertEquals(PayoutCodeGenerator.sha256("123456"), conf.getCodeHash());

        // SMS-only code notification.
        ArgumentCaptor<NotificationRequestedEvent> ev = ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("User"), eq(OWNER_ID.toString()),
                ev.capture());
        NotificationRequestedEvent event = ev.getValue();
        assertEquals("PAYOUT_CONFIRM_CODE", event.template());
        assertEquals(Set.of("SMS"), event.channels(),
                "The confirmation code must go only by SMS to prove possession of the verified phone");
        assertEquals("123456", event.params().get("code"));
        assertFalse(event.params().containsValue("0123456789"),
                "The full account number must never appear in a notification");
    }

    @Test
    void submit_name_mismatch_requires_a_reason_and_stores_it_on_the_account() {
        when(paystack.resolveAccount(anyString(), anyString()))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "JOHN DOE"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_live_2", "0123456789", "058", true));

        service.submit(OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString(),
                        "My bank still has my maiden name", null));

        ArgumentCaptor<RestaurantPayoutAccount> acc = ArgumentCaptor.forClass(RestaurantPayoutAccount.class);
        verify(accounts).save(acc.capture());
        assertEquals(PayoutAccountStatus.PENDING_OWNER_CONFIRMATION, acc.getValue().getStatus());
        assertEquals("My bank still has my maiden name", acc.getValue().getOwnerSubmittedReason());
    }

    @Test
    void submit_name_mismatch_without_reason_is_400_and_deactivates_the_subaccount() {
        when(paystack.resolveAccount(anyString(), anyString()))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "JOHN DOE"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_live_3", "0123456789", "058", true));

        ApiException ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString(),
                        null, null)));

        assertEquals("MISMATCH_REASON_REQUIRED", ex.getCode());
        assertEquals(400, ex.getStatus().value());
        verify(paystack).deactivateSubaccount("ACCT_live_3");
        verify(accounts, never()).save(any(RestaurantPayoutAccount.class));
    }

    @Test
    void preflight_cap_rejects_before_any_paystack_call() {
        when(accounts.countLiveAccounts(eq(RESTAURANT_ID), any())).thenReturn(2L);

        ApiException ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString(),
                        null, null)));

        assertEquals("PAYOUT_ACCOUNTS_LIMIT", ex.getCode());
        verifyNoInteractions(paystack);
    }

    @Test
    void rate_limit_rejects_with_429_before_any_paystack_call() {
        when(accounts.countSubmissionsSince(eq(RESTAURANT_ID), any())).thenReturn(5L);

        ApiException ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString(),
                        null, null)));

        assertEquals("PAYOUT_SUBMISSION_LIMIT", ex.getCode());
        assertEquals(429, ex.getStatus().value());
        verifyNoInteractions(paystack);
    }

    @Test
    void cap_race_at_insert_deactivates_the_subaccount() {
        when(accounts.countLiveAccounts(eq(RESTAURANT_ID), any()))
                .thenReturn(1L)   // preflight
                .thenReturn(2L);  // under the lock at insert
        when(paystack.resolveAccount(anyString(), anyString()))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "SHUAIBU ABDULLAHI"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_raced", "0123456789", "058", true));

        ApiException ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString(),
                        null, null)));

        assertEquals("PAYOUT_ACCOUNTS_LIMIT", ex.getCode());
        verify(paystack).deactivateSubaccount("ACCT_raced");
        verify(accounts, never()).save(any(RestaurantPayoutAccount.class));
    }

    @Test
    void replacement_must_belong_to_the_same_restaurant_and_be_ACTIVE() {
        UUID otherRestaurant = UUID.randomUUID();
        UUID sibling = UUID.fromString("33333333-3333-3333-3333-333333333333");
        RestaurantPayoutAccount other = RestaurantPayoutAccount.builder()
                .id(sibling).restaurantId(otherRestaurant).status(PayoutAccountStatus.ACTIVE).build();
        when(accounts.findById(sibling)).thenReturn(Optional.of(other));

        ApiException ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString(),
                        null, sibling.toString())));
        assertEquals("REPLACES_ACCOUNT_WRONG_RESTAURANT", ex.getCode());

        RestaurantPayoutAccount notActive = RestaurantPayoutAccount.builder()
                .id(sibling).restaurantId(RESTAURANT_ID)
                .status(PayoutAccountStatus.PENDING_OWNER_CONFIRMATION).build();
        when(accounts.findById(sibling)).thenReturn(Optional.of(notActive));

        ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString(),
                        null, sibling.toString())));
        assertEquals("REPLACES_ACCOUNT_NOT_ACTIVE", ex.getCode());
    }

    @Test
    void replacement_excluded_from_cap_count() {
        UUID sibling = UUID.fromString("44444444-4444-4444-4444-444444444444");
        RestaurantPayoutAccount active = RestaurantPayoutAccount.builder()
                .id(sibling).restaurantId(RESTAURANT_ID).status(PayoutAccountStatus.ACTIVE).build();
        when(accounts.findById(sibling)).thenReturn(Optional.of(active));
        when(paystack.resolveAccount(anyString(), anyString()))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "SHUAIBU ABDULLAHI"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_rep", "0123456789", "058", true));

        service.submit(OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString(),
                        null, sibling.toString()));

        ArgumentCaptor<java.util.List<UUID>> excluded = ArgumentCaptor.forClass(java.util.List.class);
        verify(accounts, atLeastOnce()).countLiveAccounts(eq(RESTAURANT_ID), excluded.capture());
        assertTrue(excluded.getValue().contains(sibling),
                "The declared replacement must be excluded from the live-count");
    }

    @Test
    void stale_token_without_full_name_claim_is_401() {
        ApiException ex = assertThrows(ApiException.class, () -> service.submit(
                OWNER_ID, "   ", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString(),
                        null, null)));
        assertEquals("STALE_TOKEN", ex.getCode());
        verifyNoInteractions(ownershipClient, paystack, accounts);
    }

    @Test
    void subaccount_business_name_is_MM_prefix_restaurantId_first8_plus_account_name() {
        when(paystack.resolveAccount(anyString(), anyString()))
                .thenReturn(new PaystackClient.ResolveResponse("0123456789", "SHUAIBU ABDULLAHI"));
        when(paystack.createSubaccount(any()))
                .thenReturn(new PaystackClient.SubaccountResponse("ACCT_live_1", "0123456789", "058", true));

        service.submit(OWNER_ID, "Abdullahi Shuaibu", BEARER,
                new AddPayoutAccountRequest("058", "0123456789", RESTAURANT_ID.toString(),
                        null, null));

        ArgumentCaptor<PaystackClient.SubaccountCreateRequest> c =
                ArgumentCaptor.forClass(PaystackClient.SubaccountCreateRequest.class);
        verify(paystack).createSubaccount(c.capture());
        assertEquals("MM-22222222 SHUAIBU ABDULLAHI", c.getValue().business_name());
    }

    // --- switchPrimary ---------------------------------------------------

    @Test
    void switch_primary_flips_the_two_ACTIVE_accounts_and_notifies_on_all_channels() {
        UUID targetId = UUID.randomUUID();
        UUID currentId = UUID.randomUUID();
        RestaurantPayoutAccount target = activeAccount(targetId, false, "058", "6789");
        RestaurantPayoutAccount current = activeAccount(currentId, true, "044", "1234");
        when(accounts.findById(targetId)).thenReturn(Optional.of(target));
        when(accounts.findByIdForUpdate(targetId)).thenReturn(Optional.of(target));
        when(accounts.findByRestaurantIdAndStatusAndPrimaryTrue(RESTAURANT_ID,
                PayoutAccountStatus.ACTIVE)).thenReturn(Optional.of(current));
        when(accounts.findByIdForUpdate(currentId)).thenReturn(Optional.of(current));

        PayoutAccountResponse resp = service.switchPrimary(BEARER, targetId);

        assertEquals(targetId, resp.id());
        assertTrue(resp.primary());
        assertFalse(current.isPrimary(), "old primary was cleared before new one was set");
        assertTrue(target.isPrimary());

        ArgumentCaptor<NotificationRequestedEvent> cap = ArgumentCaptor.forClass(NotificationRequestedEvent.class);
        verify(outbox).write(eq("notification-requested"), eq("User"),
                eq(target.getOwnerUserId().toString()), cap.capture());
        NotificationRequestedEvent sent = cap.getValue();
        assertEquals("PAYOUT_ACCOUNT_SWITCHED", sent.template());
        assertTrue(sent.channels().containsAll(Set.of("IN_APP", "EMAIL", "SMS")));
        // No payout-ready-changed: restaurant stays ready either way.
        verify(outbox, never()).write(eq("payout-ready-changed"), any(), any(), any());
    }

    @Test
    void switch_primary_is_idempotent_no_op_when_target_is_already_primary() {
        UUID targetId = UUID.randomUUID();
        RestaurantPayoutAccount target = activeAccount(targetId, true, "058", "6789");
        when(accounts.findById(targetId)).thenReturn(Optional.of(target));
        when(accounts.findByIdForUpdate(targetId)).thenReturn(Optional.of(target));

        PayoutAccountResponse resp = service.switchPrimary(BEARER, targetId);
        assertTrue(resp.primary());
        // No sibling lookup, no notification, no save.
        verify(accounts, never()).findByRestaurantIdAndStatusAndPrimaryTrue(any(), any());
        verify(outbox, never()).write(anyString(), anyString(), anyString(), any());
    }

    @Test
    void switch_primary_rejects_a_non_ACTIVE_target() {
        UUID targetId = UUID.randomUUID();
        RestaurantPayoutAccount pending = activeAccount(targetId, false, "058", "6789");
        pending.setStatus(PayoutAccountStatus.PENDING_ACTIVATION);
        when(accounts.findById(targetId)).thenReturn(Optional.of(pending));
        when(accounts.findByIdForUpdate(targetId)).thenReturn(Optional.of(pending));

        ApiException ex = assertThrows(ApiException.class, () -> service.switchPrimary(BEARER, targetId));
        assertEquals("ACCOUNT_NOT_ACTIVE", ex.getCode());
        verify(accounts, never()).findByRestaurantIdAndStatusAndPrimaryTrue(any(), any());
    }

    @Test
    void switch_primary_rejects_when_there_is_no_other_ACTIVE_primary() {
        UUID targetId = UUID.randomUUID();
        RestaurantPayoutAccount target = activeAccount(targetId, false, "058", "6789");
        when(accounts.findById(targetId)).thenReturn(Optional.of(target));
        when(accounts.findByIdForUpdate(targetId)).thenReturn(Optional.of(target));
        when(accounts.findByRestaurantIdAndStatusAndPrimaryTrue(RESTAURANT_ID,
                PayoutAccountStatus.ACTIVE)).thenReturn(Optional.empty());

        ApiException ex = assertThrows(ApiException.class, () -> service.switchPrimary(BEARER, targetId));
        assertEquals("NO_ACTIVE_PRIMARY_TO_SWAP", ex.getCode());
    }

    private static RestaurantPayoutAccount activeAccount(UUID id, boolean primary, String bank, String last4) {
        return RestaurantPayoutAccount.builder()
                .id(id).restaurantId(RESTAURANT_ID).ownerUserId(OWNER_ID)
                .bankName(bank).bankCode(bank).accountLast4(last4).accountName("Owner Name")
                .subaccountCode("ACCT_" + id)
                .status(PayoutAccountStatus.ACTIVE)
                .primary(primary)
                .confirmedAt(Instant.parse("2026-12-20T00:00:00Z"))
                .createdAt(Instant.parse("2026-12-20T00:00:00Z"))
                .updatedAt(Instant.parse("2026-12-20T00:00:00Z"))
                .build();
    }

    private static final class FixedRandom extends SecureRandom {
        private final int value;
        FixedRandom(int value) { this.value = value; }
        @Override public int nextInt(int bound) { return value; }
    }
}
