package com.mealmove.payment.repository;

import com.mealmove.payment.model.PayoutAccountStatus;
import com.mealmove.payment.model.RestaurantPayoutAccount;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RestaurantPayoutAccountRepository extends JpaRepository<RestaurantPayoutAccount, UUID> {

    /**
     * Rows that count toward the two-account cap: {@code ACTIVE} and {@code PENDING_ADMIN_REVIEW}.
     * {@code REMOVED}, {@code REPLACED} and {@code REJECTED} are history and don't count.
     *
     * <p>A {@code PENDING_ADMIN_REVIEW} row of kind {@code REPLACEMENT} is excluded via the
     * JPQL exclusion of a joined request row; we keep the query simple by passing the restaurant's
     * current replacement account ids in - the service layer builds that set after the recount.
     */
    @Query("SELECT COUNT(a) FROM RestaurantPayoutAccount a " +
           "WHERE a.restaurantId = :restaurantId " +
           "AND a.status IN ('ACTIVE','PENDING_ADMIN_REVIEW') " +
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
                               @Param("since") java.time.Instant since);
}
