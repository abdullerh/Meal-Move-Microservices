package com.mealmove.payment.repository;

import com.mealmove.payment.model.PaymentFeeSettings;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PaymentFeeSettingsRepository extends JpaRepository<PaymentFeeSettings, UUID> {

    /** The live settings: whichever row has the largest effective_from. */
    Optional<PaymentFeeSettings> findTopByOrderByEffectiveFromDesc();

    /** Append-only history, most recent first. */
    Page<PaymentFeeSettings> findAllByOrderByEffectiveFromDesc(Pageable pageable);
}
