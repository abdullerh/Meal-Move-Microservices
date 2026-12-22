package com.mealmove.authorization.repository;

import com.mealmove.authorization.enums.AgreementType;
import com.mealmove.authorization.model.AgreementVersion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.Optional;

public interface AgreementVersionRepository extends JpaRepository<AgreementVersion, String> {
    Page<AgreementVersion> findByAgreementType(AgreementType type, Pageable pageable);
    boolean existsByAgreementTypeAndVersionLabel(AgreementType type, String versionLabel);
    boolean existsByAgreementTypeAndEffectiveFrom(AgreementType type, Instant effectiveFrom);

    /** The version users must currently accept for a given agreement type. */
    Optional<AgreementVersion> findFirstByAgreementTypeAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
            AgreementType type, Instant now);
}
