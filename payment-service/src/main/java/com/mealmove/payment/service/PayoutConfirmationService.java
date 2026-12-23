package com.mealmove.payment.service;

import com.mealmove.payment.dto.ConfirmPayoutRequest;
import com.mealmove.payment.dto.PayoutAccountResponse;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.PayoutAdminReview;
import com.mealmove.payment.model.PayoutAdminReviewStatus;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.crypto.codec.Utf8;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Owner-side verification of a payout confirmation: {@link #confirm confirm}, {@link #resendCode
 * resend}, and the two cancel-hold paths (logged-in + single-use token). After a successful
 * ADD confirmation the account is handed to {@link PayoutLifecycleService} which starts the
 * 24-hour hold or activates the first account; after a successful REMOVAL confirmation it
 * starts the 24-hour removal hold.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayoutConfirmationService {

    private static final Duration CODE_TTL = Duration.ofMinutes(30);
    private static final Duration RESEND_GRACE_AFTER_EXPIRY = Duration.ofHours(24);
    private static final short CODE_ATTEMPTS = 5;
    private static final short MAX_RESENDS = 3;
    private static final Set<String> SMS_ONLY = Set.of("SMS");
    private static final Set<String> ADMIN_CHANNELS = Set.of("IN_APP", "EMAIL");
    private static final Set<String> ADMIN_AUDIENCE = Set.of("ADMIN", "SUPERADMIN");

    private final OwnershipClient ownershipClient;
    private final PaystackClient paystack;
    private final RestaurantPayoutAccountRepository accounts;
    private final PayoutConfirmationRepository confirmations;
    private final PayoutAdminReviewRepository reviews;
    private final PayoutHoldCancelTokenRepository tokens;
    private final RestaurantPayoutLockRepository locks;
    private final PayoutLifecycleService lifecycle;
    private final PayoutCodeGenerator codeGenerator;
    private final OutboxWriter outbox;
    private final Clock clock;

    @Autowired
    @Lazy
    private PayoutConfirmationService self;

    public PayoutAccountResponse confirm(UUID callerUserId, String callerFullName, String bearer,
                                         UUID accountId, ConfirmPayoutRequest body) {
        RestaurantPayoutAccount account = accounts.findById(accountId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND",
                        "No payout account with that id"));
        ownershipClient.requireOwner(account.getRestaurantId(), bearer);
        ConfirmResult result = self.applyConfirmation(accountId, body.code());
        return switch (result.outcome()) {
            case CONFIRMED -> PayoutAccountResponse.from(result.account());
            case WRONG_CODE -> throw ApiException.unprocessable("WRONG_CODE",
                    "The code you entered doesn't match; " + result.attemptsLeft() + " attempts left");
            case EXPIRED, LOCKED_OUT -> {
                // ADD-confirmation failures mark the account REJECTED inside the tx; deactivate
                // the Paystack subaccount outside the tx so a Paystack 5xx can't roll the state
                // back. REMOVAL failures leave the ACTIVE account alone - nothing to deactivate.
                if (result.account().getStatus() == PayoutAccountStatus.REJECTED) {
                    deactivateQuietly(result.account().getSubaccountCode());
                }
                String msg = result.outcome() == ConfirmOutcome.LOCKED_OUT
                        ? "Too many wrong codes; request a new one"
                        : "This code has expired; request a new one";
                throw ApiException.unprocessable("CONFIRMATION_EXPIRED", msg);
            }
        };
    }

    public enum ConfirmOutcome { CONFIRMED, WRONG_CODE, EXPIRED, LOCKED_OUT }
    public record ConfirmResult(ConfirmOutcome outcome, RestaurantPayoutAccount account, int attemptsLeft) {}

    public PayoutAccountResponse resendCode(UUID callerUserId, String callerFullName, String bearer,
                                            UUID accountId) {
        RestaurantPayoutAccount account = accounts.findById(accountId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND",
                        "No payout account with that id"));
        ownershipClient.requireOwner(account.getRestaurantId(), bearer);
        self.applyResend(accountId, callerFullName);
        return PayoutAccountResponse.from(accounts.findById(accountId).orElseThrow());
    }

    public PayoutAccountResponse cancelHoldByOwner(String bearer, UUID accountId) {
        RestaurantPayoutAccount account = accounts.findById(accountId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND",
                        "No payout account with that id"));
        ownershipClient.requireOwner(account.getRestaurantId(), bearer);
        RestaurantPayoutAccount after = self.applyCancel(accountId);
        if (after.getStatus() == PayoutAccountStatus.CANCELLED) {
            deactivateQuietly(after.getSubaccountCode());
        }
        return PayoutAccountResponse.from(after);
    }

    public PayoutAccountResponse cancelHoldByToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw ApiException.notFound("CANCEL_TOKEN_INVALID", "This cancel link is not valid");
        }
        RestaurantPayoutAccount after = self.applyCancelByToken(PayoutCodeGenerator.sha256(rawToken));
        if (after.getStatus() == PayoutAccountStatus.CANCELLED) {
            deactivateQuietly(after.getSubaccountCode());
        }
        return PayoutAccountResponse.from(after);
    }

    // --- internal @Transactional methods -----------------------------------

    /**
     * Returns an outcome instead of throwing on expected failures. The tx commits on every
     * outcome (the attempt decrement or the terminal REJECTED state must survive). The only
     * things this method still throws are preconditions checked BEFORE any mutation - a
     * missing account, no open confirmation, or an account not in the state the confirmation
     * was opened for. Those roll back cleanly because no DB write has happened yet.
     */
    @Transactional
    public ConfirmResult applyConfirmation(UUID accountId, String code) {
        // Standard lock order: resolve restaurantId with a peek, take the restaurant lock,
        // THEN FOR UPDATE the account under both locks. Keeping this order consistent across
        // every path that touches both locks avoids restaurant/account deadlocks.
        UUID restaurantId = accounts.findById(accountId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND",
                        "No payout account with that id"))
                .getRestaurantId();
        locks.ensureRow(restaurantId);
        locks.lock(restaurantId);
        RestaurantPayoutAccount account = accounts.findByIdForUpdate(accountId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND",
                        "No payout account with that id"));
        PayoutConfirmation confirmation = confirmations.findOpenForUpdate(accountId)
                .orElseThrow(() -> ApiException.conflict("NO_OPEN_CONFIRMATION",
                        "There is no open confirmation on this account"));

        // Re-check account state AFTER both locks, BEFORE any write.
        if (confirmation.getKind() == PayoutConfirmationKind.REMOVAL) {
            if (account.getStatus() != PayoutAccountStatus.ACTIVE) {
                throw ApiException.conflict("ACCOUNT_NOT_ACTIVE",
                        "Only an active account can be removed");
            }
        } else if (account.getStatus() != PayoutAccountStatus.PENDING_OWNER_CONFIRMATION) {
            throw ApiException.conflict("ACCOUNT_NOT_AWAITING_CONFIRMATION",
                    "This account is not awaiting owner confirmation");
        }

        Instant now = clock.instant();
        if (now.isAfter(confirmation.getExpiresAt())) {
            markConfirmationExpired(confirmation, now);
            failAccountIfAdd(account, confirmation.getKind(), now);
            return new ConfirmResult(ConfirmOutcome.EXPIRED, account, 0);
        }

        if (!codeMatches(code, confirmation.getCodeHash())) {
            short left = (short) (confirmation.getAttemptsRemaining() - 1);
            confirmation.setAttemptsRemaining(left);
            if (left <= 0) {
                markConfirmationExpired(confirmation, now);
                failAccountIfAdd(account, confirmation.getKind(), now);
                return new ConfirmResult(ConfirmOutcome.LOCKED_OUT, account, 0);
            }
            confirmations.save(confirmation);
            return new ConfirmResult(ConfirmOutcome.WRONG_CODE, account, left);
        }

        confirmation.setStatus(PayoutConfirmationStatus.CONSUMED);
        confirmation.setDecidedAt(now);
        confirmations.save(confirmation);

        // Restaurant lock already held from the top of this method - lifecycle methods are
        // safe to call.
        if (confirmation.getKind() == PayoutConfirmationKind.REMOVAL) {
            lifecycle.startRemovalHold(account);
        } else { // ADD
            boolean nameMatched = account.getOwnerSubmittedReason() == null;
            if (nameMatched) {
                lifecycle.activateOrStartHold(account);
            } else {
                account.setStatus(PayoutAccountStatus.PENDING_ADMIN_REVIEW);
                account.setConfirmedAt(now);
                account.setUpdatedAt(now);
                accounts.save(account);
                PayoutAdminReview review = PayoutAdminReview.builder()
                        .id(UUID.randomUUID())
                        .accountId(account.getId())
                        .ownerReason(account.getOwnerSubmittedReason())
                        .status(PayoutAdminReviewStatus.OPEN)
                        .createdAt(now)
                        .build();
                reviews.save(review);
                outbox.write("notification-requested", "Restaurant",
                        account.getRestaurantId().toString(),
                        new NotificationRequestedEvent(null, ADMIN_AUDIENCE, ADMIN_CHANNELS,
                                "ADMIN_PAYOUT_REVIEW_OPEN",
                                Map.of("restaurantId", account.getRestaurantId().toString(),
                                        "bankName", account.getBankName(),
                                        "accountLast4", account.getAccountLast4(),
                                        "ownerReason", account.getOwnerSubmittedReason()),
                                now));
            }
        }
        return new ConfirmResult(ConfirmOutcome.CONFIRMED, account, 0);
    }

    @Transactional
    public void applyResend(UUID accountId, String callerFullName) {
        // Standard lock order: restaurant first (resolved by a peek), then account FOR UPDATE.
        // This serialises with the scheduler's rejectStaleUnconfirmed on both locks, so a
        // resend and a stale-reject can't interleave.
        UUID restaurantId = accounts.findById(accountId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND", "no account"))
                .getRestaurantId();
        locks.ensureRow(restaurantId);
        locks.lock(restaurantId);
        RestaurantPayoutAccount account = accounts.findByIdForUpdate(accountId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND", "no account"));
        PayoutConfirmation confirmation = confirmations
                .findByAccountIdOrderByCreatedAtDesc(accountId).stream().findFirst()
                .orElseThrow(() -> ApiException.conflict("NO_OPEN_CONFIRMATION",
                        "There is no confirmation on this account"));
        // Re-check status AFTER both locks. The scheduler could have REJECTED the account
        // between our peek and our FOR UPDATE load; owner cancel could have CANCELLED it; etc.
        if (confirmation.getKind() == PayoutConfirmationKind.ADD
                && account.getStatus() != PayoutAccountStatus.PENDING_OWNER_CONFIRMATION) {
            throw ApiException.conflict("CANNOT_RESEND",
                    "This account is no longer awaiting confirmation");
        }
        if (confirmation.getKind() == PayoutConfirmationKind.REMOVAL
                && account.getStatus() != PayoutAccountStatus.ACTIVE) {
            throw ApiException.conflict("CANNOT_RESEND",
                    "This account is no longer active");
        }

        Instant now = clock.instant();
        boolean openOrRecentlyExpired = confirmation.getStatus() == PayoutConfirmationStatus.OPEN
                || (confirmation.getStatus() == PayoutConfirmationStatus.EXPIRED
                    && confirmation.getExpiresAt().isAfter(now.minus(RESEND_GRACE_AFTER_EXPIRY)));
        if (!openOrRecentlyExpired) {
            throw ApiException.conflict("CANNOT_RESEND",
                    "This confirmation is past the 24-hour resend grace window");
        }
        if (confirmation.getResendsUsed() >= MAX_RESENDS) {
            throw ApiException.tooManyRequests("RESEND_LIMIT",
                    "You've requested the maximum 3 codes for this account");
        }

        PayoutCodeGenerator.Generated g = codeGenerator.generate();
        confirmation.setCodeHash(g.codeHash());
        confirmation.setAttemptsRemaining(CODE_ATTEMPTS);
        confirmation.setResendsUsed((short) (confirmation.getResendsUsed() + 1));
        confirmation.setStatus(PayoutConfirmationStatus.OPEN);
        confirmation.setExpiresAt(now.plus(CODE_TTL));
        confirmation.setDecidedAt(null);
        confirmations.save(confirmation);

        String name = callerFullName == null ? "" : callerFullName;
        outbox.write("notification-requested", "User", account.getOwnerUserId().toString(),
                new NotificationRequestedEvent(account.getOwnerUserId(), null, SMS_ONLY,
                        "PAYOUT_CONFIRM_CODE",
                        Map.of("fullName", name,
                                "code", g.code(),
                                "bankName", account.getBankName(),
                                "accountLast4", account.getAccountLast4()),
                        now));
    }

    @Transactional
    public RestaurantPayoutAccount applyCancel(UUID accountId) {
        // Standard lock order: restaurant first (resolved by a peek), then account FOR UPDATE.
        UUID restaurantId = accounts.findById(accountId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND", "no account"))
                .getRestaurantId();
        locks.ensureRow(restaurantId);
        locks.lock(restaurantId);
        RestaurantPayoutAccount account = accounts.findByIdForUpdate(accountId)
                .orElseThrow(() -> ApiException.notFound("PAYOUT_ACCOUNT_NOT_FOUND", "no account"));
        // Status is re-checked INSIDE both locks by cancelHold(): the scheduler could have
        // promoted or finalised this account between our peek and our FOR UPDATE load, in
        // which case there's no hold to cancel.
        return cancelHold(account);
    }

    @Transactional
    public RestaurantPayoutAccount applyCancelByToken(String tokenHash) {
        PayoutHoldCancelToken token = tokens.findByTokenHash(tokenHash)
                .orElseThrow(() -> ApiException.notFound("CANCEL_TOKEN_INVALID",
                        "This cancel link is not valid"));
        // Peek the account to resolve the restaurant id for the lock order. Token.accountId
        // never changes once the token is issued, so this read-without-lock is safe.
        RestaurantPayoutAccount peek = accounts.findById(token.getAccountId())
                .orElseThrow(() -> ApiException.notFound("CANCEL_TOKEN_INVALID",
                        "This cancel link is no longer valid"));
        locks.ensureRow(peek.getRestaurantId());
        locks.lock(peek.getRestaurantId());
        // Re-read the token under the restaurant lock so a concurrent cancel-by-owner can't
        // consume the same token twice.
        PayoutHoldCancelToken fresh = tokens.findByTokenHash(tokenHash)
                .orElseThrow(() -> ApiException.notFound("CANCEL_TOKEN_INVALID",
                        "This cancel link is no longer valid"));
        Instant now = clock.instant();
        if (fresh.getConsumedAt() != null || !fresh.getExpiresAt().isAfter(now)) {
            throw ApiException.notFound("CANCEL_TOKEN_INVALID",
                    "This cancel link is no longer valid");
        }
        RestaurantPayoutAccount account = accounts.findByIdForUpdate(token.getAccountId())
                .orElseThrow(() -> ApiException.notFound("CANCEL_TOKEN_INVALID",
                        "This cancel link is no longer valid"));
        // cancelHold() re-checks the status under both locks.
        return cancelHold(account);
    }

    // --- helpers -----------------------------------------------------------

    private RestaurantPayoutAccount cancelHold(RestaurantPayoutAccount account) {
        switch (account.getStatus()) {
            case PENDING_ACTIVATION -> lifecycle.cancelActivationHold(account);
            case PENDING_REMOVAL    -> lifecycle.cancelRemovalHold(account);
            default -> throw ApiException.conflict("NOT_IN_HOLD",
                    "This account is not in a cancellable hold");
        }
        return account;
    }

    private void markConfirmationExpired(PayoutConfirmation confirmation, Instant now) {
        confirmation.setStatus(PayoutConfirmationStatus.EXPIRED);
        confirmation.setDecidedAt(now);
        confirmations.save(confirmation);
    }

    /** ADD-confirmation expiry or attempts-exhausted: reject the account. REMOVAL leaves it. */
    private void failAccountIfAdd(RestaurantPayoutAccount account,
                                  PayoutConfirmationKind kind, Instant now) {
        if (kind != PayoutConfirmationKind.ADD) return;
        if (account.getStatus() != PayoutAccountStatus.PENDING_OWNER_CONFIRMATION) return;
        account.setStatus(PayoutAccountStatus.REJECTED);
        account.setUpdatedAt(now);
        accounts.save(account);
        outbox.write("notification-requested", "User", account.getOwnerUserId().toString(),
                new NotificationRequestedEvent(account.getOwnerUserId(), null,
                        PayoutLifecycleService.ALL_CHANNELS,
                        "PAYOUT_CHANGE_REJECTED",
                        Map.of("bankName", account.getBankName(),
                                "accountLast4", account.getAccountLast4(),
                                "reason", "Confirmation expired or too many wrong codes"),
                        now));
    }

    private static boolean codeMatches(String code, String storedHash) {
        String computed = PayoutCodeGenerator.sha256(code);
        return MessageDigest.isEqual(Utf8.encode(computed), Utf8.encode(storedHash));
    }

    private void deactivateQuietly(String subaccountCode) {
        try {
            paystack.deactivateSubaccount(subaccountCode);
        } catch (Exception ex) {
            log.warn("Could not deactivate Paystack subaccount {}: {}",
                    subaccountCode, ex.getMessage());
        }
    }
}
