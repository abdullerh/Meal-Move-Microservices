package com.mealmove.payment.service;

import com.mealmove.payment.config.PayoutProperties;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.event.PayoutReadyChangedEvent;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.PayoutHoldCancelToken;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PayoutHoldCancelTokenRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.repository.RestaurantPayoutLockRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Shared lifecycle transitions used by the confirm path, the admin-approve path and the hold
 * scheduler. Every method here mutates DB + outbox; none makes a Paystack call or an HTTP
 * hop. All callers are responsible for having locked the restaurant row (via
 * {@link RestaurantPayoutLockRepository}) BEFORE invoking any of these methods. Methods here
 * carry no {@code @Transactional}: they inherit whatever tx the caller opened.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayoutLifecycleService {

    public static final Duration ACTIVATION_HOLD = Duration.ofHours(24);
    public static final Set<String> ALL_CHANNELS = Set.of("IN_APP", "EMAIL", "SMS");

    private final RestaurantPayoutAccountRepository accounts;
    private final PayoutHoldCancelTokenRepository tokens;
    private final PayoutTokenGenerator tokenGenerator;
    private final OutboxWriter outbox;
    private final PayoutProperties payoutProperties;
    private final Clock clock;

    /**
     * Owner just confirmed the account (or admin just approved a mismatch). Either promote
     * straight to ACTIVE (first account for the restaurant) or start the 24-hour hold.
     */
    public void activateOrStartHold(RestaurantPayoutAccount account) {
        Instant now = clock.instant();
        account.setConfirmedAt(now);
        boolean restaurantHasActive = accounts.existsByRestaurantIdAndStatus(
                account.getRestaurantId(), PayoutAccountStatus.ACTIVE);
        if (!restaurantHasActive) {
            account.setStatus(PayoutAccountStatus.ACTIVE);
            account.setPrimary(true);
            account.setUpdatedAt(now);
            accounts.save(account);
            outbox.write("payout-ready-changed", "Restaurant", account.getRestaurantId().toString(),
                    new PayoutReadyChangedEvent(account.getRestaurantId(), true, now));
            notifyOwnerAccountActive(account, now);
        } else {
            account.setStatus(PayoutAccountStatus.PENDING_ACTIVATION);
            account.setHoldUntil(now.plus(ACTIVATION_HOLD));
            account.setUpdatedAt(now);
            accounts.save(account);
            String rawToken = createCancelToken(account.getId(), account.getHoldUntil(), now);
            notifyOwnerHoldStarted(account, rawToken, now);
        }
    }

    /**
     * Activation hold elapsed: promote PENDING_ACTIVATION → ACTIVE. If this is a replacement,
     * the sibling it replaces is marked REPLACED in the same tx and the primary slot moves.
     */
    public void promoteAfterHold(RestaurantPayoutAccount account) {
        Instant now = clock.instant();
        if (account.getReplacesAccountId() != null) {
            RestaurantPayoutAccount sibling = accounts.findByIdForUpdate(account.getReplacesAccountId())
                    .orElse(null);
            if (sibling != null && sibling.getRestaurantId().equals(account.getRestaurantId())
                    && sibling.getStatus() == PayoutAccountStatus.ACTIVE) {
                boolean siblingWasPrimary = sibling.isPrimary();
                sibling.setStatus(PayoutAccountStatus.REPLACED);
                sibling.setPrimary(false);
                sibling.setUpdatedAt(now);
                accounts.save(sibling);
                account.setStatus(PayoutAccountStatus.ACTIVE);
                account.setPrimary(siblingWasPrimary);
                account.setHoldUntil(null);
                account.setUpdatedAt(now);
                accounts.save(account);
                // payout-ready-changed only when the primary moved to a different row. The
                // restaurant stays ready either way, so omit the event when primary moved.
                return;
            }
        }
        account.setStatus(PayoutAccountStatus.ACTIVE);
        account.setPrimary(false);
        account.setHoldUntil(null);
        account.setUpdatedAt(now);
        accounts.save(account);
        notifyOwnerAccountActive(account, now);
    }

    /**
     * Owner just confirmed a REMOVAL. Flip to PENDING_REMOVAL, start the 24-hour hold, and
     * send the cancellable alert on all channels.
     */
    public void startRemovalHold(RestaurantPayoutAccount account) {
        Instant now = clock.instant();
        account.setStatus(PayoutAccountStatus.PENDING_REMOVAL);
        account.setHoldUntil(now.plus(ACTIVATION_HOLD));
        account.setUpdatedAt(now);
        accounts.save(account);
        String rawToken = createCancelToken(account.getId(), account.getHoldUntil(), now);
        notifyOwnerRemovalStarted(account, rawToken, now);
    }

    /** Removal hold elapsed: flip to REMOVED. Promote the surviving ACTIVE sibling if any. */
    public void finaliseRemoval(RestaurantPayoutAccount account) {
        Instant now = clock.instant();
        boolean wasPrimary = account.isPrimary();
        account.setStatus(PayoutAccountStatus.REMOVED);
        account.setPrimary(false);
        account.setHoldUntil(null);
        account.setUpdatedAt(now);
        accounts.save(account);
        if (wasPrimary) {
            // If a sibling still ACTIVE exists, promote it to primary; else the restaurant
            // loses its payout capability.
            boolean anotherActive = accounts.existsByRestaurantIdAndStatus(
                    account.getRestaurantId(), PayoutAccountStatus.ACTIVE);
            if (!anotherActive) {
                outbox.write("payout-ready-changed", "Restaurant",
                        account.getRestaurantId().toString(),
                        new PayoutReadyChangedEvent(account.getRestaurantId(), false, now));
            }
        }
    }

    /** Owner or token-bearer cancelled an ACTIVATION hold: terminal CANCELLED. */
    public void cancelActivationHold(RestaurantPayoutAccount account) {
        Instant now = clock.instant();
        account.setStatus(PayoutAccountStatus.CANCELLED);
        account.setHoldUntil(null);
        account.setUpdatedAt(now);
        accounts.save(account);
        consumeToken(account.getId(), now);
        notifyOwnerHoldCancelled(account, now);
    }

    /** Owner or token-bearer cancelled a REMOVAL hold: restore to ACTIVE. */
    public void cancelRemovalHold(RestaurantPayoutAccount account) {
        Instant now = clock.instant();
        account.setStatus(PayoutAccountStatus.ACTIVE);
        account.setHoldUntil(null);
        account.setUpdatedAt(now);
        accounts.save(account);
        consumeToken(account.getId(), now);
        notifyOwnerHoldCancelled(account, now);
    }

    // --- internals ---------------------------------------------------------

    private String createCancelToken(UUID accountId, Instant expiresAt, Instant now) {
        PayoutTokenGenerator.Generated g = tokenGenerator.generate();
        PayoutHoldCancelToken row = PayoutHoldCancelToken.builder()
                .accountId(accountId)
                .tokenHash(g.tokenHash())
                .expiresAt(expiresAt)
                .createdAt(now)
                .build();
        // Upsert so a repeat hold on the same account (e.g. cancel-then-resubmit path) can't
        // collide with an older token row.
        tokens.save(row);
        return g.token();
    }

    private void consumeToken(UUID accountId, Instant now) {
        tokens.findById(accountId).ifPresent(t -> {
            if (t.getConsumedAt() == null) {
                t.setConsumedAt(now);
                tokens.save(t);
            }
        });
    }

    private void notifyOwnerAccountActive(RestaurantPayoutAccount a, Instant now) {
        outbox.write("notification-requested", "User", a.getOwnerUserId().toString(),
                new NotificationRequestedEvent(a.getOwnerUserId(), null, ALL_CHANNELS,
                        "PAYOUT_ACCOUNT_ADDED",
                        Map.of("bankName", a.getBankName(), "accountLast4", a.getAccountLast4()),
                        now));
    }

    private void notifyOwnerHoldStarted(RestaurantPayoutAccount a, String rawToken, Instant now) {
        outbox.write("notification-requested", "User", a.getOwnerUserId().toString(),
                new NotificationRequestedEvent(a.getOwnerUserId(), null, ALL_CHANNELS,
                        "PAYOUT_HOLD_STARTED",
                        Map.of("bankName", a.getBankName(),
                                "accountLast4", a.getAccountLast4(),
                                "holdUntilIso", a.getHoldUntil().toString(),
                                "cancelUrl", cancelUrl(rawToken)),
                        now));
    }

    private void notifyOwnerRemovalStarted(RestaurantPayoutAccount a, String rawToken, Instant now) {
        outbox.write("notification-requested", "User", a.getOwnerUserId().toString(),
                new NotificationRequestedEvent(a.getOwnerUserId(), null, ALL_CHANNELS,
                        "PAYOUT_REMOVAL_STARTED",
                        Map.of("bankName", a.getBankName(),
                                "accountLast4", a.getAccountLast4(),
                                "holdUntilIso", a.getHoldUntil().toString(),
                                "cancelUrl", cancelUrl(rawToken)),
                        now));
    }

    private void notifyOwnerHoldCancelled(RestaurantPayoutAccount a, Instant now) {
        outbox.write("notification-requested", "User", a.getOwnerUserId().toString(),
                new NotificationRequestedEvent(a.getOwnerUserId(), null, ALL_CHANNELS,
                        "PAYOUT_HOLD_CANCELLED",
                        Map.of("bankName", a.getBankName(), "accountLast4", a.getAccountLast4()),
                        now));
    }

    private String cancelUrl(String rawToken) {
        String base = payoutProperties.cancelLinkBase();
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base + "/payouts/cancel-hold/" + rawToken;
    }
}
