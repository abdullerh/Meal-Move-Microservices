package com.mealmove.payment.service;

import com.mealmove.payment.dto.AddPayoutAccountRequest;
import com.mealmove.payment.dto.PayoutAccountResponse;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.event.PayoutReadyChangedEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.PayoutChangeKind;
import com.mealmove.payment.model.PayoutChangeRequest;
import com.mealmove.payment.model.PayoutChangeStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PayoutChangeRequestRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.repository.RestaurantPayoutLockRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Owner-only flow for adding a payout account to a restaurant. The sequence is:
 * <ol>
 *   <li>Ownership check against vendor-service (outside any tx).</li>
 *   <li>Cheap early read: 2 non-REPLACEMENT PENDING+ACTIVE rows means cap - 409 early.</li>
 *   <li>Outside tx: resolve the account name via Paystack, then create a subaccount
 *       ALWAYS (matched or not).</li>
 *   <li>Short tx: lock the restaurant row, recount, insert, open review on mismatch, write
 *       the owner notification and the {@code payout-ready-changed} event - all together.</li>
 *   <li>If the recount cap fires inside the tx, bubble up and deactivate the subaccount on
 *       Paystack outside the (rolled-back) tx.</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayoutAccountService {

    private static final int MAX_LIVE_ACCOUNTS = 2;
    private static final int MAX_SUBMISSIONS_PER_DAY = 5;
    private static final Duration SUBMISSION_WINDOW = Duration.ofHours(24);
    private static final Duration CODE_TTL = Duration.ofMinutes(30);
    private static final short CODE_ATTEMPTS = 5;
    private static final Set<String> OWNER_CHANNELS = Set.of("IN_APP", "EMAIL", "SMS");

    private final OwnershipClient ownershipClient;
    private final PaystackClient paystack;
    private final RestaurantPayoutAccountRepository accounts;
    private final PayoutChangeRequestRepository changeRequests;
    private final RestaurantPayoutLockRepository locks;
    private final OutboxWriter outbox;
    private final PayoutCodeGenerator codeGenerator;
    private final Clock clock;

    // Self-proxy so the @Transactional insert method actually opens a tx when called from
    // a public non-transactional method on this bean (Spring AOP doesn't intercept self).
    @Autowired
    @Lazy
    private PayoutAccountService self;

    public PayoutAccountResponse submit(UUID callerUserId, String callerFullName,
                                        String bearer, AddPayoutAccountRequest request) {
        if (callerFullName == null || callerFullName.isBlank()) {
            throw ApiException.unauthorized("STALE_TOKEN",
                    "Please sign in again to perform this action");
        }
        UUID restaurantId = parseUuid(request.restaurantId());

        // Step 1: ownership check - vendor-service call, no tx open.
        ownershipClient.requireOwner(restaurantId, bearer);

        // Step 2: cap + rate-limit preflight, under the restaurant lock, BEFORE any Paystack
        // call. Rejecting here means we never create a Paystack subaccount we'd have to deactivate.
        self.preflightLocked(restaurantId);

        // Step 3: outside any tx - resolve + create subaccount.
        PaystackClient.ResolveResponse resolved = paystack.resolveAccount(
                request.bankCode(), request.accountNumber());
        PaystackClient.SubaccountResponse subaccount = paystack.createSubaccount(
                new PaystackClient.SubaccountCreateRequest(
                        businessName(restaurantId, resolved.account_name()),
                        request.bankCode(),            // settlement_bank
                        request.accountNumber(),       // account_number
                        0));                            // percentage_charge; real split on init

        boolean matched = NameMatcher.matches(callerFullName, resolved.account_name());

        // Step 4: insert under lock, with a recount that may still reject. On cap reject,
        // deactivate the subaccount we just created, outside the (rolled-back) tx.
        try {
            RestaurantPayoutAccount account = self.insertLocked(
                    callerUserId, callerFullName, request, resolved, subaccount, matched);
            return PayoutAccountResponse.from(account);
        } catch (ApiException ex) {
            if ("PAYOUT_ACCOUNTS_LIMIT".equals(ex.getCode())) {
                deactivateSubaccountQuietly(subaccount.subaccount_code());
            }
            throw ex;
        }
    }

    public List<PayoutAccountResponse> list(UUID restaurantId, String bearer) {
        ownershipClient.requireOwner(restaurantId, bearer);
        return accounts.findByRestaurantIdOrderByCreatedAtDesc(restaurantId).stream()
                .map(PayoutAccountResponse::from)
                .toList();
    }

    // --- internals ---------------------------------------------------------

    /**
     * Under the restaurant lock, enforces the cap and the rate limit before any Paystack
     * call. On breach throws the appropriate {@link ApiException} so submit() can fail fast
     * without having to deactivate a Paystack subaccount.
     */
    @Transactional
    public void preflightLocked(UUID restaurantId) {
        locks.ensureRow(restaurantId);
        locks.lock(restaurantId);
        enforceCap(restaurantId);
        enforceRateLimit(restaurantId);
    }

    @Transactional
    public RestaurantPayoutAccount insertLocked(UUID ownerUserId, String ownerFullName,
                                                AddPayoutAccountRequest request,
                                                PaystackClient.ResolveResponse resolved,
                                                PaystackClient.SubaccountResponse subaccount,
                                                boolean matched) {
        UUID restaurantId = parseUuid(request.restaurantId());

        locks.ensureRow(restaurantId);
        locks.lock(restaurantId);

        // The preflight already passed under the lock before Paystack calls; this recount is
        // the race belt-and-braces for two concurrent submits that both preflight successfully.
        enforceCap(restaurantId);

        PayoutAccountStatus status = matched
                ? PayoutAccountStatus.ACTIVE
                : PayoutAccountStatus.PENDING_ADMIN_REVIEW;

        boolean willBePrimary = matched && !hasPrimary(restaurantId);
        Instant now = clock.instant();
        UUID accountId = UUID.randomUUID();

        RestaurantPayoutAccount account = RestaurantPayoutAccount.builder()
                .id(accountId)
                .restaurantId(restaurantId)
                .ownerUserId(ownerUserId)
                .bankName(request.bankCode()) // human-friendly name is wired up in a later stage
                .bankCode(request.bankCode())
                .accountLast4(request.accountNumber().substring(request.accountNumber().length() - 4))
                .accountName(resolved.account_name())
                .subaccountCode(subaccount.subaccount_code())
                .status(status)
                .primary(willBePrimary)
                .createdAt(now)
                .updatedAt(now)
                .build();
        accounts.save(account);

        if (matched) {
            if (willBePrimary) {
                outbox.write("payout-ready-changed", "Restaurant", restaurantId.toString(),
                        new PayoutReadyChangedEvent(restaurantId, true, now));
            }
        } else {
            PayoutCodeGenerator.Generated generated = codeGenerator.generate();
            PayoutChangeRequest review = PayoutChangeRequest.builder()
                    .id(UUID.randomUUID())
                    .restaurantId(restaurantId)
                    .accountId(accountId)
                    .kind(PayoutChangeKind.NAME_MISMATCH)
                    .codeHash(generated.codeHash())
                    .attemptsRemaining(CODE_ATTEMPTS)
                    .status(PayoutChangeStatus.OPEN)
                    .requestedBy(ownerUserId)
                    .expiresAt(now.plus(CODE_TTL))
                    .createdAt(now)
                    .build();
            changeRequests.save(review);

            Map<String, String> params = Map.of(
                    "fullName", ownerFullName,
                    "code", generated.code(),
                    "bankName", account.getBankName(),
                    "accountLast4", account.getAccountLast4());
            outbox.write("notification-requested", "User", ownerUserId.toString(),
                    new NotificationRequestedEvent(ownerUserId, null, OWNER_CHANNELS,
                            "PAYOUT_CHANGE_REQUESTED", params, now));
        }

        return account;
    }

    private void enforceCap(UUID restaurantId) {
        long live = accounts.countLiveAccounts(restaurantId, replacementExcluded());
        if (live >= MAX_LIVE_ACCOUNTS) {
            throw ApiException.conflict("PAYOUT_ACCOUNTS_LIMIT",
                    "A restaurant can have at most 2 payout accounts");
        }
    }

    private void enforceRateLimit(UUID restaurantId) {
        Instant since = clock.instant().minus(SUBMISSION_WINDOW);
        long recent = accounts.countSubmissionsSince(restaurantId, since);
        if (recent >= MAX_SUBMISSIONS_PER_DAY) {
            throw ApiException.tooManyRequests("PAYOUT_SUBMISSION_LIMIT",
                    "Too many payout-account submissions in the last 24 hours");
        }
    }

    /**
     * {@code business_name} shown on Paystack's dashboard. Prefixed with {@code MM-<first 8
     * chars of restaurantId>} so the Meal Move subaccount is easy to spot in Paystack's UI
     * and tie back to a restaurant without exposing the full UUID.
     */
    private static String businessName(UUID restaurantId, String accountName) {
        String shortId = restaurantId.toString().substring(0, 8);
        return "MM-" + shortId + " " + accountName;
    }

    private boolean hasPrimary(UUID restaurantId) {
        return accounts.findByRestaurantIdAndStatusAndPrimaryTrue(
                restaurantId, PayoutAccountStatus.ACTIVE).isPresent();
    }

    private void deactivateSubaccountQuietly(String subaccountCode) {
        try {
            paystack.deactivateSubaccount(subaccountCode);
        } catch (Exception ex) {
            log.warn("Could not deactivate Paystack subaccount {} after cap-reject: {}",
                    subaccountCode, ex.getMessage());
        }
    }

    /**
     * Part 2's submit path creates no REPLACEMENT requests; later stages will fill this in.
     * The query's {@code IN ()} needs at least one id, so we return a sentinel.
     */
    private List<UUID> replacementExcluded() {
        return List.of(new UUID(0L, 0L));
    }

    private static UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("INVALID_RESTAURANT_ID",
                    "restaurantId is not a valid UUID");
        }
    }
}
