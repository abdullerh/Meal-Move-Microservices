package com.mealmove.payment.repository;

import com.mealmove.payment.model.PayoutAdminReview;
import com.mealmove.payment.model.PayoutAdminReviewStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PayoutAdminReviewRepository extends JpaRepository<PayoutAdminReview, UUID> {

    List<PayoutAdminReview> findByStatusOrderByCreatedAtAsc(PayoutAdminReviewStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM PayoutAdminReview r WHERE r.id = :id")
    Optional<PayoutAdminReview> findByIdForUpdate(@Param("id") UUID id);
}
