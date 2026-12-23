package com.mealmove.payment.repository;

import com.mealmove.payment.model.AttemptStatus;
import com.mealmove.payment.model.PaymentAttempt;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentAttemptRepository extends JpaRepository<PaymentAttempt, UUID> {

    Optional<PaymentAttempt> findByReference(String reference);

    /** Latest attempt for an order, highest attempt_no first. Used by initialize to decide whether to reuse. */
    @Query("SELECT a FROM PaymentAttempt a WHERE a.orderId = :orderId ORDER BY a.attemptNo DESC")
    List<PaymentAttempt> findLatestForOrder(@Param("orderId") UUID orderId, Pageable pageable);

    @Query("SELECT COALESCE(MAX(a.attemptNo), 0) FROM PaymentAttempt a WHERE a.orderId = :orderId")
    int maxAttemptNoForOrder(@Param("orderId") UUID orderId);

    @Query("SELECT a FROM PaymentAttempt a WHERE a.status = :status AND a.initializedAt < :before")
    List<PaymentAttempt> findByStatusInitializedBefore(@Param("status") AttemptStatus status,
                                                        @Param("before") Instant before,
                                                        Pageable pageable);
}
