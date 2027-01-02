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

    /** Every row on an attempt still open to change (not RECOVERED, not REVERSED). */
    @Query("""
           SELECT r FROM VendorDebtRecovery r
           WHERE r.paymentAttemptId = :attemptId
             AND r.status IN (com.mealmove.payment.model.VendorDebtRecoveryStatus.RESERVED,
                              com.mealmove.payment.model.VendorDebtRecoveryStatus.RECOVERED)
           """)
    List<VendorDebtRecovery> findLiveByAttempt(@Param("attemptId") UUID attemptId);

    /**
     * Step e recovery path: RESERVED rows on this attempt, plus RELEASED rows (late success
     * after the attempt was first marked ABANDONED or FAILED — the slice was really
     * collected in the end).
     */
    @Query("""
           SELECT r FROM VendorDebtRecovery r
           WHERE r.paymentAttemptId = :attemptId
             AND r.status IN (com.mealmove.payment.model.VendorDebtRecoveryStatus.RESERVED,
                              com.mealmove.payment.model.VendorDebtRecoveryStatus.RELEASED)
           """)
    List<VendorDebtRecovery> findRecoverableByAttempt(@Param("attemptId") UUID attemptId);

    /** Step e reverse path: RECOVERED rows on an attempt that has just been refunded. */
    @Query("""
           SELECT r FROM VendorDebtRecovery r
           WHERE r.paymentAttemptId = :attemptId
             AND r.status = com.mealmove.payment.model.VendorDebtRecoveryStatus.RECOVERED
           """)
    List<VendorDebtRecovery> findRecoveredByAttempt(@Param("attemptId") UUID attemptId);

    /**
     * Sum of {@code amount_kobo} across every RESERVED row on a debt. Used by
     * {@link com.mealmove.payment.service.VendorDebtService#recoverForAttempt} to clamp
     * {@code vendor_debts.reserved_kobo} after a late recovery may have pushed outstanding
     * below reserved (CHECK constraint {@code ck_vendor_debt_reserved_le_outstanding}).
     */
    @Query("""
           SELECT COALESCE(SUM(r.amountKobo), 0) FROM VendorDebtRecovery r
           WHERE r.vendorDebtId = :debtId
             AND r.status = com.mealmove.payment.model.VendorDebtRecoveryStatus.RESERVED
           """)
    long sumReservedByDebt(@Param("debtId") UUID debtId);
}
