package com.mealmove.payment.repository;

import com.mealmove.payment.model.PaymentAttempt;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentAttemptRepository extends JpaRepository<PaymentAttempt, UUID> {

    Optional<PaymentAttempt> findByReference(String reference);

    /**
     * Row-level FOR UPDATE on one attempt. Used by release paths that need to freeze the
     * attempt row before they take the per-restaurant lock (service-wide lock order:
     * attempt row → restaurant lock → debts).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM PaymentAttempt a WHERE a.id = :id")
    Optional<PaymentAttempt> findByIdForUpdate(@Param("id") UUID id);

    /** Latest attempt for an order, highest attempt_no first. Used by initialize to decide whether to reuse. */
    @Query("SELECT a FROM PaymentAttempt a WHERE a.orderId = :orderId ORDER BY a.attemptNo DESC")
    List<PaymentAttempt> findLatestForOrder(@Param("orderId") UUID orderId, Pageable pageable);

    @Query("SELECT COALESCE(MAX(a.attemptNo), 0) FROM PaymentAttempt a WHERE a.orderId = :orderId")
    int maxAttemptNoForOrder(@Param("orderId") UUID orderId);

    /**
     * The single SUCCESS attempt for an order (the partial unique index guarantees at most one).
     * Used by the refund-requested listener to find the attempt a refund should attach to.
     */
    @Query("SELECT a FROM PaymentAttempt a WHERE a.orderId = :orderId AND a.status = 'SUCCESS'")
    Optional<PaymentAttempt> findSuccessForOrder(@Param("orderId") UUID orderId);

    /**
     * True when the order has a SUCCESS attempt that is not {@code exceptId}. Used by the
     * webhook's duplicate-SUCCESS pre-check: it lets the apply tx record PAID_NEEDS_REFUND
     * up front instead of catching the partial unique index violation.
     */
    @Query("SELECT COUNT(a) > 0 FROM PaymentAttempt a " +
           "WHERE a.orderId = :orderId AND a.status = 'SUCCESS' AND a.id <> :exceptId")
    boolean existsOtherSuccessForOrder(@Param("orderId") UUID orderId, @Param("exceptId") UUID exceptId);

    /**
     * Phase A - early catch-up while the order's payment window is still open.
     * PENDING attempts older than {@code earlyCutoff}, whose effective window close is
     * still in the future (NULL stored window → fall back to {@code initialized_at + 20m},
     * so V1 rows still get swept), and that haven't been verified recently.
     *
     * <p>Native query so Postgres can do the interval arithmetic and read the partial index.
     */
    @Query(value = """
            SELECT * FROM payment_attempts
             WHERE status = 'PENDING'
               AND initialized_at < :earlyCutoff
               AND (last_verified_at IS NULL OR last_verified_at < :verifyFloor)
               AND COALESCE(order_payment_expires_at, initialized_at + INTERVAL '20 minutes') > :now
             ORDER BY initialized_at ASC
            """, nativeQuery = true)
    List<PaymentAttempt> findPhaseACandidates(@Param("now") Instant now,
                                              @Param("earlyCutoff") Instant earlyCutoff,
                                              @Param("verifyFloor") Instant verifyFloor,
                                              Pageable pageable);

    /**
     * Phase B (pending) - one final verify after the window closed + grace. A PENDING attempt
     * that reaches Phase B always transitions out of PENDING in the same tick (SUCCESS,
     * FAILED or ABANDONED), so the {@code last_verified_at} check is a safety belt, not
     * the thing that stops repeat verifies.
     */
    @Query(value = """
            SELECT * FROM payment_attempts
             WHERE status = 'PENDING'
               AND COALESCE(order_payment_expires_at, initialized_at + INTERVAL '20 minutes') < :windowClosedBy
               AND initialized_at > :recoveryFloor
               AND (last_verified_at IS NULL OR last_verified_at < :verifyFloor)
             ORDER BY initialized_at ASC
            """, nativeQuery = true)
    List<PaymentAttempt> findPhaseBPendingCandidates(@Param("windowClosedBy") Instant windowClosedBy,
                                                    @Param("recoveryFloor") Instant recoveryFloor,
                                                    @Param("verifyFloor") Instant verifyFloor,
                                                    Pageable pageable);

    /**
     * Phase B (recovery) - back-off re-verify for ABANDONED and FAILED-with-failure-code-
     * ABANDONED attempts. Re-verifies at four slots after {@code finalized_at}:
     * 10 minutes, 1 hour, 6 hours, 24 hours. After the 24h slot has fired once the OR chain
     * is false forever (last_verified_at is already past every slot), so re-sweeping stops.
     * {@code recoveryFloor} is an index-friendly upper bound on the total window.
     *
     * <p>Kept in lock-step with {@code PendingVerificationScheduler#RECOVERY_SLOTS}.
     */
    @Query(value = """
            SELECT * FROM payment_attempts
             WHERE (status = 'ABANDONED' OR (status = 'FAILED' AND failure_code = 'ABANDONED'))
               AND finalized_at IS NOT NULL
               AND finalized_at > :recoveryFloor
               AND (
                     (COALESCE(last_verified_at, finalized_at) < finalized_at + INTERVAL '10 minutes'
                      AND :now >= finalized_at + INTERVAL '10 minutes')
                  OR (COALESCE(last_verified_at, finalized_at) < finalized_at + INTERVAL '1 hour'
                      AND :now >= finalized_at + INTERVAL '1 hour')
                  OR (COALESCE(last_verified_at, finalized_at) < finalized_at + INTERVAL '6 hours'
                      AND :now >= finalized_at + INTERVAL '6 hours')
                  OR (COALESCE(last_verified_at, finalized_at) < finalized_at + INTERVAL '24 hours'
                      AND :now >= finalized_at + INTERVAL '24 hours')
               )
             ORDER BY finalized_at ASC
            """, nativeQuery = true)
    List<PaymentAttempt> findPhaseBRecoveryCandidates(@Param("now") Instant now,
                                                     @Param("recoveryFloor") Instant recoveryFloor,
                                                     Pageable pageable);
}
