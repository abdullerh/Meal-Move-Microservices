package com.mealmove.payment.repository;

import com.mealmove.payment.model.Refund;
import com.mealmove.payment.model.RefundStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RefundRepository extends JpaRepository<Refund, UUID> {

    Optional<Refund> findByPaymentAttemptId(UUID paymentAttemptId);

    Optional<Refund> findByPaystackRefundId(String paystackRefundId);

    /** The backup scan: refunds queued for retry whose next_retry_at is already due. */
    @Query("""
           SELECT r FROM Refund r
           WHERE r.status = :status AND r.nextRetryAt IS NOT NULL AND r.nextRetryAt <= :now
           ORDER BY r.nextRetryAt
           """)
    List<Refund> findPendingDue(@Param("status") RefundStatus status,
                                @Param("now")    Instant now);

    /** ON_HOLD rows whose last_alerted_at is older than the cutoff; used for the 24h re-alert. */
    @Query("""
           SELECT r FROM Refund r
           WHERE r.status = com.mealmove.payment.model.RefundStatus.ON_HOLD
             AND (r.lastAlertedAt IS NULL OR r.lastAlertedAt <= :cutoff)
           ORDER BY r.createdAt
           """)
    List<Refund> findOnHoldNeedingAlert(@Param("cutoff") Instant cutoff);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Refund r WHERE r.id = :id")
    Optional<Refund> findByIdForUpdate(@Param("id") UUID id);
}
