package com.mealmove.payment.repository;

import com.mealmove.payment.model.VendorDebt;
import com.mealmove.payment.model.VendorDebtStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface VendorDebtRepository extends JpaRepository<VendorDebt, UUID> {

    Optional<VendorDebt> findByRefundId(UUID refundId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM VendorDebt d WHERE d.id = :id")
    Optional<VendorDebt> findByIdForUpdate(@Param("id") UUID id);

    /** Open-ended planner read: every live debt for a restaurant, oldest first. */
    @Query("""
           SELECT d FROM VendorDebt d
           WHERE d.restaurantId = :restaurantId
             AND d.status IN (com.mealmove.payment.model.VendorDebtStatus.AWAITING_REFUND,
                              com.mealmove.payment.model.VendorDebtStatus.OPEN)
           ORDER BY d.createdAt
           """)
    List<VendorDebt> findLiveByRestaurant(@Param("restaurantId") UUID restaurantId);

    /** Visibility endpoint: whatever the given order triggered. */
    List<VendorDebt> findByOrderIdOrderByCreatedAt(UUID orderId);

    /** Sum of outstanding_kobo for OPEN debts. AWAITING_REFUND is excluded on purpose. */
    @Query("""
           SELECT COALESCE(SUM(d.outstandingKobo), 0)
           FROM VendorDebt d
           WHERE d.restaurantId = :restaurantId
             AND d.status = com.mealmove.payment.model.VendorDebtStatus.OPEN
           """)
    long sumOutstanding(@Param("restaurantId") UUID restaurantId);
}
