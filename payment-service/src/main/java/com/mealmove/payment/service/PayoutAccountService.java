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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Owner-only submission of a payout account. Every new or replacement account starts life in
 * {@link PayoutAccountStatus#PENDING_OWNER_CONFIRMATION}: the owner receives a 6-digit code
 * by SMS and must type it back via {@link PayoutConfirmationService#confirm}. Only then does
 * the account move to ACTIVE (first account) or PENDING_ACTIVATION (24-hour hold), or to
 * PENDING_ADMIN_REVIEW if the Paystack-resolved name didn't match the owner's full name.
 * <p>
 * Everything Paystack-facing lives here; vendor-service never sees Paystack. Ownership is
 * verified by calling vendor-service with the caller's own bearer, outside any transaction.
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
    private static final Set<String> SMS_ONLY = Set.of("SMS");

    private final OwnershipClient ownershipClient;
    private final PaystackClient paystack;
    private final RestaurantPayoutAccountRepository accounts;
    private final PayoutConfirmationRepository confirmations;
    private final RestaurantPayoutLockRepository locks;
    private final OutboxWriter outbox;
    private final PayoutCodeGenerator codeGenerator;
    private final Clock clock;

    @Autowired
    @Lazy
    private PayoutAccountService self;

    public PayoutAccountResponse submit(UUID callerUserId, String callerFullName, String bearer,
                                        AddPayoutAccountRequest request) {
        if (callerFullName == null || callerFullName.isBlank()) {
            throw ApiException.unauthorized("STALE_TOKEN",
                    "Please sign in again to perform this action");
        }
        UUID restaurantId = parseUuid(request.restaurantId(), "restaurantId");
        UUID replacesAccountId = parseOptionalUuid(request.replacesAccountId(), "replacesAccountId");

        // Step 1: ownership check against vendor-service, no tx open.
        ownershipClient.requireOwner(restaurantId, bearer);

        // Step 2: preflight cap + rate-limit under the restaurant lock, before any Paystack call.
        self.preflightLocked(restaurantId, replacesAccountId);

        // Step 3: outside any tx - resolve + create subaccount.
        PaystackClient.ResolveResponse resolved = paystack.resolveAccount(
                request.bankCode(), request.accountNumber());
        PaystackClient.SubaccountResponse subaccount = paystack.createSubaccount(
                new PaystackClient.SubaccountCreateRequest(
                        businessName(restaurantId, resolved.account_name()),
                        request.bankCode(), request.accountNumber(), 0));

        boolean matched = NameMatcher.matches(callerFullName, resolved.account_name());
        String reason = request.mismatchReason() == null ? "" : request.mismatchReason().trim();
        if (!matched && reason.isBlank()) {
            // The owner must say why the names differ (bank uses an older name, maiden name,
            // etc.). Deactivate the subaccount we just created and bail.
            deactivateSubaccountQuietly(subaccount.subaccount_code());
            throw ApiException.badRequest("MISMATCH_REASON_REQUIRED",
                    "The bank-resolved name does not match your profile; please add a short reason");
        }

        // Step 4: insert under the lock with a recount that may still reject. On cap, the
        // subaccount we just created is deactivated outside the rolled-back tx.
        try {
            RestaurantPayoutAccount account = self.insertLocked(
                    callerUserId, callerFullName, request, replacesAccountId, resolved,
                    subaccount, matched, matched ? null : reason);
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

    /**
     * Instantly flips primary between two ACTIVE accounts of the same restaurant. There is
     * no 24-hour hold here because the swap only takes effect on new payments, and both
     * sides are already fully-confirmed ACTIVE accounts. No {@code payout-ready-changed}
     * event because the restaurant stays ready either way.
     */
    public PayoutAccountResponse switchPrimary(String bearer, UUID targetId) {
        RestaurantPayoutAccount peek = accounts.findById(targetId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND",
                        "No payout account with that id"));
        // HTTP ownership check outside the tx, same as submit/requestRemoval.
        ownershipClient.requireOwner(peek.getRestaurantId(), bearer);
        return PayoutAccountResponse.from(self.applySwitchPrimaryLocked(targetId));
    }

    /** Opens a REMOVAL confirmation for an ACTIVE account and sends the owner an SMS code. */
    public void requestRemoval(UUID callerUserId, String bearer, UUID accountId) {
        RestaurantPayoutAccount account = accounts.findById(accountId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND",
                        "No payout account with that id"));
        ownershipClient.requireOwner(account.getRestaurantId(), bearer);
        if (account.getStatus() != PayoutAccountStatus.ACTIVE) {
            throw ApiException.conflict("ACCOUNT_NOT_ACTIVE",
                    "Only an active account can be removed");
        }
        self.openRemovalConfirmationLocked(callerUserId, account);
    }

    // --- internals ---------------------------------------------------------

    @Transactional
    public RestaurantPayoutAccount applySwitchPrimaryLocked(UUID targetId) {
        // Peek inside the tx too, so a 404 raised before the lock looks the same as after.
        RestaurantPayoutAccount peek = accounts.findById(targetId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND",
                        "No payout account with that id"));
        // Standard lock order: restaurant first, then each account FOR UPDATE.
        locks.ensureRow(peek.getRestaurantId());
        locks.lock(peek.getRestaurantId());

        RestaurantPayoutAccount target = accounts.findByIdForUpdate(targetId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND",
                        "No payout account with that id"));
        // Idempotent no-op: already primary.
        if (target.isPrimary()) return target;
        if (target.getStatus() != PayoutAccountStatus.ACTIVE) {
            throw ApiException.conflict("ACCOUNT_NOT_ACTIVE",
                    "Only an active account can become primary");
        }
        RestaurantPayoutAccount currentPrimary = accounts
                .findByRestaurantIdAndStatusAndPrimaryTrue(target.getRestaurantId(),
                        PayoutAccountStatus.ACTIVE)
                .orElseThrow(() -> ApiException.conflict("NO_ACTIVE_PRIMARY_TO_SWAP",
                        "No active primary to swap with"));
        RestaurantPayoutAccount currentForUpdate = accounts.findByIdForUpdate(currentPrimary.getId())
                .orElseThrow(() -> ApiException.conflict("NO_ACTIVE_PRIMARY_TO_SWAP",
                        "No active primary to swap with"));
        // Re-check status AFTER the row lock.
        if (currentForUpdate.getStatus() != PayoutAccountStatus.ACTIVE
                || !currentForUpdate.isPrimary()) {
            throw ApiException.conflict("NO_ACTIVE_PRIMARY_TO_SWAP",
                    "No active primary to swap with");
        }

        Instant now = clock.instant();
        // Order matters: the partial unique index enforces at most one primary per
        // restaurant. Clear the old primary first, then set the new - never both at once.
        currentForUpdate.setPrimary(false);
        currentForUpdate.setUpdatedAt(now);
        accounts.saveAndFlush(currentForUpdate);
        target.setPrimary(true);
        target.setUpdatedAt(now);
        accounts.saveAndFlush(target);

        // Notify the owner on all channels. fullName is left out: notification-service's
        // renderer fills it from the user directory.
        outbox.write("notification-requested", "User", target.getOwnerUserId().toString(),
                new NotificationRequestedEvent(target.getOwnerUserId(), null,
                        PayoutLifecycleService.ALL_CHANNELS,
                        "PAYOUT_ACCOUNT_SWITCHED",
                        Map.of("bankName", target.getBankName(),
                                "accountLast4", target.getAccountLast4()),
                        now));
        return target;
    }

    @Transactional
    public void preflightLocked(UUID restaurantId, UUID replacesAccountId) {
        locks.ensureRow(restaurantId);
        locks.lock(restaurantId);
        validateReplacement(restaurantId, replacesAccountId);
        enforceCap(restaurantId, replacementExcludedIds(replacesAccountId));
        enforceRateLimit(restaurantId);
    }

    @Transactional
    public RestaurantPayoutAccount insertLocked(UUID ownerUserId, String ownerFullName,
                                                AddPayoutAccountRequest request,
                                                UUID replacesAccountId,
                                                PaystackClient.ResolveResponse resolved,
                                                PaystackClient.SubaccountResponse subaccount,
                                                boolean matched, String mismatchReason) {
        UUID restaurantId = parseUuid(request.restaurantId(), "restaurantId");

        locks.ensureRow(restaurantId);
        locks.lock(restaurantId);
        validateReplacement(restaurantId, replacesAccountId);
        enforceCap(restaurantId, replacementExcludedIds(replacesAccountId));

        Instant now = clock.instant();
        UUID accountId = UUID.randomUUID();
        RestaurantPayoutAccount account = RestaurantPayoutAccount.builder()
                .id(accountId)
                .restaurantId(restaurantId)
                .ownerUserId(ownerUserId)
                .bankName(request.bankCode()) // human-friendly bank name is wired up later
                .bankCode(request.bankCode())
                .accountLast4(request.accountNumber().substring(request.accountNumber().length() - 4))
                .accountName(resolved.account_name())
                .subaccountCode(subaccount.subaccount_code())
                .status(PayoutAccountStatus.PENDING_OWNER_CONFIRMATION)
                .primary(false)
                .ownerSubmittedReason(matched ? null : mismatchReason)
                .replacesAccountId(replacesAccountId)
                .createdAt(now)
                .updatedAt(now)
                .build();
        accounts.save(account);

        PayoutCodeGenerator.Generated g = codeGenerator.generate();
        PayoutConfirmation confirmation = PayoutConfirmation.builder()
                .id(UUID.randomUUID())
                .accountId(accountId)
                .kind(PayoutConfirmationKind.ADD)
                .codeHash(g.codeHash())
                .attemptsRemaining(CODE_ATTEMPTS)
                .resendsUsed((short) 0)
                .status(PayoutConfirmationStatus.OPEN)
                .expiresAt(now.plus(CODE_TTL))
                .createdAt(now)
                .build();
        confirmations.save(confirmation);

        // Code goes on SMS ONLY: the point is to prove possession of the verified phone, so
        // email/in-app would let a stolen login read the code.
        outbox.write("notification-requested", "User", ownerUserId.toString(),
                new NotificationRequestedEvent(ownerUserId, null, SMS_ONLY,
                        "PAYOUT_CONFIRM_CODE",
                        Map.of("fullName", ownerFullName,
                                "code", g.code(),
                                "bankName", account.getBankName(),
                                "accountLast4", account.getAccountLast4()),
                        now));

        return account;
    }

    @Transactional
    public void openRemovalConfirmationLocked(UUID callerUserId, RestaurantPayoutAccount account) {
        // Reject if there's already an open confirmation on this account - the owner hasn't
        // finished the previous one.
        if (confirmations.findFirstByAccountIdAndStatus(account.getId(),
                PayoutConfirmationStatus.OPEN).isPresent()) {
            throw ApiException.conflict("CONFIRMATION_IN_PROGRESS",
                    "There is already an open confirmation for this account");
        }
        Instant now = clock.instant();
        PayoutCodeGenerator.Generated g = codeGenerator.generate();
        confirmations.save(PayoutConfirmation.builder()
                .id(UUID.randomUUID())
                .accountId(account.getId())
                .kind(PayoutConfirmationKind.REMOVAL)
                .codeHash(g.codeHash())
                .attemptsRemaining(CODE_ATTEMPTS)
                .resendsUsed((short) 0)
                .status(PayoutConfirmationStatus.OPEN)
                .expiresAt(now.plus(CODE_TTL))
                .createdAt(now)
                .build());

        // fullName is left out on purpose: notification-service's renderer fills it from the
        // user directory when a payout-flow sender does not supply one.
        outbox.write("notification-requested", "User", account.getOwnerUserId().toString(),
                new NotificationRequestedEvent(account.getOwnerUserId(), null, SMS_ONLY,
                        "PAYOUT_CONFIRM_CODE",
                        Map.of("code", g.code(),
                                "bankName", account.getBankName(),
                                "accountLast4", account.getAccountLast4()),
                        now));
    }

    private void validateReplacement(UUID restaurantId, UUID replacesAccountId) {
        if (replacesAccountId == null) return;
        RestaurantPayoutAccount sibling = accounts.findById(replacesAccountId)
                .orElseThrow(() -> ApiException.badRequest("REPLACES_ACCOUNT_NOT_FOUND",
                        "replacesAccountId does not exist"));
        if (!sibling.getRestaurantId().equals(restaurantId)) {
            throw ApiException.badRequest("REPLACES_ACCOUNT_WRONG_RESTAURANT",
                    "replacesAccountId belongs to a different restaurant");
        }
        if (sibling.getStatus() != PayoutAccountStatus.ACTIVE) {
            throw ApiException.badRequest("REPLACES_ACCOUNT_NOT_ACTIVE",
                    "replacesAccountId must point at an ACTIVE account");
        }
    }

    private void enforceCap(UUID restaurantId, List<UUID> excludedIds) {
        long live = accounts.countLiveAccounts(restaurantId, excludedIds);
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
     * chars of restaurantId>} so a Meal Move subaccount is easy to spot and tie back to a
     * restaurant without exposing the full UUID.
     */
    private static String businessName(UUID restaurantId, String accountName) {
        return "MM-" + restaurantId.toString().substring(0, 8) + " " + accountName;
    }

    private void deactivateSubaccountQuietly(String subaccountCode) {
        try {
            paystack.deactivateSubaccount(subaccountCode);
        } catch (Exception ex) {
            log.warn("Could not deactivate Paystack subaccount {}: {}", subaccountCode, ex.getMessage());
        }
    }

    /**
     * The IN () clause in {@code countLiveAccounts} needs at least one element. When there's
     * no replacement, we pass a sentinel UUID that cannot collide with a real row.
     */
    private List<UUID> replacementExcludedIds(UUID replacesAccountId) {
        return replacesAccountId == null
                ? List.of(new UUID(0L, 0L))
                : List.of(replacesAccountId);
    }

    private static UUID parseUuid(String raw, String field) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("INVALID_" + field.toUpperCase(),
                    field + " is not a valid UUID");
        }
    }

    private static UUID parseOptionalUuid(String raw, String field) {
        if (raw == null || raw.isBlank()) return null;
        return parseUuid(raw, field);
    }

    /** Package-private accessor for other services to find the latest confirmation. */
    public Optional<PayoutConfirmation> openConfirmation(UUID accountId) {
        return confirmations.findFirstByAccountIdAndStatus(accountId, PayoutConfirmationStatus.OPEN);
    }
}
