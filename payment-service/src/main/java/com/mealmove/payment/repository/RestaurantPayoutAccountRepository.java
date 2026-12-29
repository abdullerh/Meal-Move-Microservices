package com.mealmove.payment.repository;

import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RestaurantPayoutAccountRepository extends JpaRepository<RestaurantPayoutAccount, UUID> {

    /**
     * Statuses that count toward the two-account cap.
     * <ul>
     *   <li>Every {@code PENDING_*} status (OWNER_CONFIRMATION, ADMIN_REVIEW, ACTIVATION, REMOVAL)
     *       — each represents a live slot an owner has committed to, with Paystack resources attached.</li>
     *   <li>{@code ACTIVE} — the current usable account.</li>
     * </ul>
     * Terminal rows ({@code REMOVED}, {@code REPLACED}, {@code REJECTED}, {@code CANCELLED})
     * never count. A declared replacement (row whose {@code replaces_account_id} is non-null)
     * is excluded by the service layer via the {@code excludedIds} parameter so it doesn't
     * double-count with the sibling it will replace.
     */
    @Query("SELECT COUNT(a) FROM RestaurantPayoutAccount a " +
           "WHERE a.restaurantId = :restaurantId " +
           "AND a.status IN ('PENDING_OWNER_CONFIRMATION','PENDING_ADMIN_REVIEW'," +
           "                 'PENDING_ACTIVATION','PENDING_REMOVAL','ACTIVE') " +
           "AND a.id NOT IN :excludedIds")
    long countLiveAccounts(@Param("restaurantId") UUID restaurantId,
                           @Param("excludedIds") List<UUID> excludedIds);

    List<RestaurantPayoutAccount> findByRestaurantIdOrderByCreatedAtDesc(UUID restaurantId);

    Optional<RestaurantPayoutAccount> findByRestaurantIdAndStatusAndPrimaryTrue(UUID restaurantId,
                                                                               PayoutAccountStatus status);

    /** Counts submissions for a restaurant in the past rolling window, across ALL statuses. */
    @Query("SELECT COUNT(a) FROM RestaurantPayoutAccount a " +
           "WHERE a.restaurantId = :restaurantId AND a.createdAt > :since")
    long countSubmissionsSince(@Param("restaurantId") UUID restaurantId,
                               @Param("since") Instant since);

    /** Any ACTIVE account for a restaurant, used to decide whether a confirmed account needs a hold. */
    boolean existsByRestaurantIdAndStatus(UUID restaurantId, PayoutAccountStatus status);

    /** Pessimistic-locked account load for the hold scheduler and confirm path. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM RestaurantPayoutAccount a WHERE a.id = :id")
    Optional<RestaurantPayoutAccount> findByIdForUpdate(@Param("id") UUID id);

    /** Accounts whose activation hold has elapsed. */
    @Query("SELECT a FROM RestaurantPayoutAccount a " +
           "WHERE a.status = com.mealmove.payment.model.PayoutAccountStatus.PENDING_ACTIVATION " +
           "AND a.holdUntil <= :now")
    List<RestaurantPayoutAccount> findActivationHoldsDue(@Param("now") Instant now);

    /** Accounts whose removal hold has elapsed. */
    @Query("SELECT a FROM RestaurantPayoutAccount a " +
           "WHERE a.status = com.mealmove.payment.model.PayoutAccountStatus.PENDING_REMOVAL " +
           "AND a.holdUntil <= :now")
    List<RestaurantPayoutAccount> findRemovalHoldsDue(@Param("now") Instant now);

    /** Accounts stuck in PENDING_OWNER_CONFIRMATION past the 24-hour auto-reject cutoff. */
    @Query("SELECT a FROM RestaurantPayoutAccount a " +
           "WHERE a.status = com.mealmove.payment.model.PayoutAccountStatus.PENDING_OWNER_CONFIRMATION " +
           "AND a.createdAt <= :cutoff")
    List<RestaurantPayoutAccount> findStaleUnconfirmed(@Param("cutoff") Instant cutoff);

    /**
     * Reverse lookup used by the refund-requested listener: an attempt stores the subaccount
     * code it split to, which uniquely identifies the restaurant and the current owner.
     * Returns the newest matching row so a replaced account still resolves cleanly.
     */
    Optional<RestaurantPayoutAccount> findFirstBySubaccountCodeOrderByCreatedAtDesc(String subaccountCode);
}
