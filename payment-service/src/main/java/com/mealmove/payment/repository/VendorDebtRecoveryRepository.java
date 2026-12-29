package com.mealmove.payment.repository;

import com.mealmove.payment.model.VendorDebtRecovery;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface VendorDebtRecoveryRepository extends JpaRepository<VendorDebtRecovery, UUID> {

    Optional<VendorDebtRecovery> findByVendorDebtIdAndPaymentAttemptId(UUID vendorDebtId,
                                                                      UUID paymentAttemptId);

    /** Every live recovery on an attempt; step e resolves these in a batch. */
    @Query("""
           SELECT r FROM VendorDebtRecovery r
           WHERE r.paymentAttemptId = :attemptId
             AND r.status IN (com.mealmove.payment.model.VendorDebtRecoveryStatus.RESERVED,
                              com.mealmove.payment.model.VendorDebtRecoveryStatus.RECOVERED)
           """)
    List<VendorDebtRecovery> findLiveByAttempt(@Param("attemptId") UUID attemptId);
}
