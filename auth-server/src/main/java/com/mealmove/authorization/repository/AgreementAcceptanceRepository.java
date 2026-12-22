// ===== AgreementAcceptanceRepository.java =====
package com.mealmove.authorization.repository;

import com.mealmove.authorization.model.AgreementAcceptance;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface AgreementAcceptanceRepository extends JpaRepository<AgreementAcceptance, UUID> {
    boolean existsByUserIdAndAgreementVersionHash(UUID userId, String versionHash);
}