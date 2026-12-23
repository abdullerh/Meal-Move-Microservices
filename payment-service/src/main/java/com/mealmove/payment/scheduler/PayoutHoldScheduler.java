package com.mealmove.payment.scheduler;

import com.mealmove.payment.config.PayoutProperties;
import com.mealmove.payment.event.NotificationRequestedEvent;
import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.PayoutConfirmation;
import com.mealmove.payment.model.PayoutConfirmationStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import com.mealmove.payment.outbox.OutboxWriter;
import com.mealmove.payment.repository.PayoutConfirmationRepository;
import com.mealmove.payment.repository.RestaurantPayoutAccountRepository;
import com.mealmove.payment.repository.RestaurantPayoutLockRepository;
import com.mealmove.payment.service.PaystackClient;
import com.mealmove.payment.service.PayoutLifecycleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Minute-by-minute sweep over payout accounts whose state changes on a timer:
 * <ol>
 *   <li>PENDING_ACTIVATION rows whose 24-hour hold has elapsed are promoted to ACTIVE (and the
 *       sibling they replace is marked REPLACED, if any).</li>
 *   <li>PENDING_REMOVAL rows whose 24-hour hold has elapsed are finalised as REMOVED.</li>
 *   <li>PENDING_OWNER_CONFIRMATION rows still sitting there 24 hours after submission are
 *       rejected and their Paystack subaccount deactivated.</li>
 * </ol>
 * Each row is handled in its own short transaction via the {@code @Autowired @Lazy self}
 * proxy, so one bad row doesn't poison the whole batch.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PayoutHoldScheduler {

    private final RestaurantPayoutAccountRepository accounts;
    private final PayoutConfirmationRepository confirmations;
    private final RestaurantPayoutLockRepository locks;
    private final PayoutLifecycleService lifecycle;
    private final PaystackClient paystack;
    private final OutboxWriter outbox;
    private final PayoutProperties payoutProperties;
    private final Clock clock;

    @Autowired
    @Lazy
    private PayoutHoldScheduler self;

    @Scheduled(fixedDelayString = "${mealmove.payout.hold-sweep-interval}")
    public void sweep() {
        Instant now = clock.instant();
        List<RestaurantPayoutAccount> activations = accounts.findActivationHoldsDue(now);
        for (RestaurantPayoutAccount row : activations) {
            try {
                self.promoteActivation(row.getId());
            } catch (Exception ex) {
                log.warn("promoteActivation failed for account {}: {}", row.getId(), ex.getMessage());
            }
        }
        List<RestaurantPayoutAccount> removals = accounts.findRemovalHoldsDue(now);
        for (RestaurantPayoutAccount row : removals) {
            try {
                self.finaliseRemoval(row.getId());
            } catch (Exception ex) {
                log.warn("finaliseRemoval failed for account {}: {}", row.getId(), ex.getMessage());
            }
        }
        Instant cutoff = now.minus(payoutProperties.staleAfter());
        List<RestaurantPayoutAccount> stale = accounts.findStaleUnconfirmed(cutoff);
        for (RestaurantPayoutAccount row : stale) {
            try {
                self.rejectStaleUnconfirmed(row.getId());
            } catch (Exception ex) {
                log.warn("rejectStaleUnconfirmed failed for account {}: {}", row.getId(), ex.getMessage());
            }
        }
    }

    @Transactional
    public void promoteActivation(UUID accountId) {
        // Standard lock order: peek account to resolve restaurantId, take the restaurant lock,
        // THEN FOR UPDATE the account under both locks.
        RestaurantPayoutAccount peek = accounts.findById(accountId).orElse(null);
        if (peek == null) return;
        locks.ensureRow(peek.getRestaurantId());
        locks.lock(peek.getRestaurantId());
        RestaurantPayoutAccount account = accounts.findByIdForUpdate(accountId).orElse(null);
        if (account == null) return;
        // Re-check INSIDE both locks. A concurrent cancel-hold could have committed between
        // our batch's findActivationHoldsDue() and our FOR UPDATE load - the account's
        // current status is the source of truth; stale eligibility is ignored.
        if (account.getStatus() != PayoutAccountStatus.PENDING_ACTIVATION) return;
        if (account.getHoldUntil() == null || account.getHoldUntil().isAfter(clock.instant())) return;
        lifecycle.promoteAfterHold(account);
    }

    @Transactional
    public void finaliseRemoval(UUID accountId) {
        RestaurantPayoutAccount peek = accounts.findById(accountId).orElse(null);
        if (peek == null) return;
        locks.ensureRow(peek.getRestaurantId());
        locks.lock(peek.getRestaurantId());
        RestaurantPayoutAccount account = accounts.findByIdForUpdate(accountId).orElse(null);
        if (account == null) return;
        if (account.getStatus() != PayoutAccountStatus.PENDING_REMOVAL) return;
        if (account.getHoldUntil() == null || account.getHoldUntil().isAfter(clock.instant())) return;
        lifecycle.finaliseRemoval(account);
        deactivateQuietly(account.getSubaccountCode());
    }

    @Transactional
    public void rejectStaleUnconfirmed(UUID accountId) {
        RestaurantPayoutAccount peek = accounts.findById(accountId).orElse(null);
        if (peek == null) return;
        locks.ensureRow(peek.getRestaurantId());
        locks.lock(peek.getRestaurantId());
        RestaurantPayoutAccount account = accounts.findByIdForUpdate(accountId).orElse(null);
        if (account == null) return;
        if (account.getStatus() != PayoutAccountStatus.PENDING_OWNER_CONFIRMATION) return;
        Instant cutoff = clock.instant().minus(payoutProperties.staleAfter());
        if (account.getCreatedAt().isAfter(cutoff)) return;

        Instant now = clock.instant();
        confirmations.findOpenForUpdate(accountId).ifPresent(c -> {
            c.setStatus(PayoutConfirmationStatus.EXPIRED);
            c.setDecidedAt(now);
            confirmations.save(c);
        });
        account.setStatus(PayoutAccountStatus.REJECTED);
        account.setUpdatedAt(now);
        accounts.save(account);
        outbox.write("notification-requested", "User", account.getOwnerUserId().toString(),
                new NotificationRequestedEvent(account.getOwnerUserId(), null,
                        PayoutLifecycleService.ALL_CHANNELS,
                        "PAYOUT_CHANGE_REJECTED",
                        Map.of("bankName", account.getBankName(),
                                "accountLast4", account.getAccountLast4(),
                                "reason", "You didn't confirm this account within 24 hours"),
                        now));
        deactivateQuietly(account.getSubaccountCode());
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
