package com.mealmove.payment.repository;

import com.mealmove.payment.model.PayoutHoldCancelToken;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PayoutHoldCancelTokenRepository extends JpaRepository<PayoutHoldCancelToken, UUID> {

    Optional<PayoutHoldCancelToken> findByTokenHash(String tokenHash);
}
