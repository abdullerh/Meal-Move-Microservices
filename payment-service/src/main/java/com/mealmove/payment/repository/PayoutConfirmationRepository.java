package com.mealmove.payment.repository;

import com.mealmove.payment.model.PayoutConfirmation;
import com.mealmove.payment.model.PayoutConfirmationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface PayoutConfirmationRepository extends JpaRepository<PayoutConfirmation, UUID> {

    /** Latest confirmation for an account (OPEN, or most recent terminal one). */
    @Query("SELECT c FROM PayoutConfirmation c WHERE c.accountId = :accountId " +
           "ORDER BY c.createdAt DESC")
    java.util.List<PayoutConfirmation> findByAccountIdOrderByCreatedAtDesc(@Param("accountId") UUID accountId);

    Optional<PayoutConfirmation> findFirstByAccountIdAndStatus(UUID accountId,
                                                               PayoutConfirmationStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM PayoutConfirmation c WHERE c.accountId = :accountId " +
           "AND c.status = com.mealmove.payment.model.PayoutConfirmationStatus.OPEN")
    Optional<PayoutConfirmation> findOpenForUpdate(@Param("accountId") UUID accountId);

    /** Load any confirmation by id for update (used by resend-code even when EXPIRED). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM PayoutConfirmation c WHERE c.id = :id")
    Optional<PayoutConfirmation> findByIdForUpdate(@Param("id") UUID id);
}
