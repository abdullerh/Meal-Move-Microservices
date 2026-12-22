package com.mealmove.authorization.service;

import com.mealmove.authorization.controller.AdminAgreementController.AgreementResponse;
import com.mealmove.authorization.controller.AdminAgreementController.PublishAgreementRequest;
import com.mealmove.authorization.enums.AgreementType;
import com.mealmove.authorization.enums.UserStatus;
import com.mealmove.authorization.exception.ApiException;
import com.mealmove.authorization.model.AgreementVersion;
import com.mealmove.authorization.repository.AgreementVersionRepository;
import com.mealmove.authorization.repository.RoleRepository;
import com.mealmove.authorization.repository.UserRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminAgreementService {
    private final AgreementVersionRepository versions;
    private final RoleRepository roles;
    private final UserRepository users;
    private final EntityManager entityManager;

    public Page<AgreementResponse> versions(AgreementType type, Pageable pageable) {
        return (type == null ? versions.findAll(pageable) : versions.findByAgreementType(type, pageable))
                .map(AdminAgreementService::response);
    }

    public AgreementResponse version(String hash) {
        return response(versions.findById(hash)
                .orElseThrow(() -> ApiException.notFound("AGREEMENT_NOT_FOUND", "Agreement version not found")));
    }

    public AgreementResponse current(AgreementType type) {
        return response(versions.findFirstByAgreementTypeAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                type, Instant.now()).orElseThrow(() -> ApiException.notFound(
                        "AGREEMENT_NOT_FOUND", "No effective agreement exists for this type")));
    }

    @Transactional
    public AgreementResponse publish(UUID actor, PublishAgreementRequest request) {
        roles.lockAdminRole().orElseThrow(() -> new IllegalStateException("ADMIN role missing"));
        var admin = users.findWithRolesById(actor)
                .orElseThrow(() -> ApiException.forbidden("ADMIN_ACCESS_REVOKED", "Administrator not found"));
        if (admin.getStatus() != UserStatus.ACTIVE || !admin.hasRole("ADMIN")) {
            throw ApiException.forbidden("ADMIN_ACCESS_REVOKED", "An active administrator account is required");
        }

        Instant effectiveFrom = request.effectiveFrom() != null ? request.effectiveFrom() : Instant.now();

        AgreementVersion version = AgreementVersion.create(request.agreementType(), request.versionLabel(),
                request.content(), effectiveFrom);
        if (versions.existsById(version.getHash())
                || versions.existsByAgreementTypeAndVersionLabel(request.agreementType(), request.versionLabel())
                || versions.existsByAgreementTypeAndEffectiveFrom(request.agreementType(), effectiveFrom)) {
            throw ApiException.conflict("AGREEMENT_ALREADY_EXISTS",
                    "Agreement content, version label, or effective time is already in use");
        }
        entityManager.persist(version);
        entityManager.flush();
        return response(version);
    }

    private static AgreementResponse response(AgreementVersion version) {
        return new AgreementResponse(version.getHash(), version.getAgreementType(), version.getVersionLabel(),
                version.getContent(), version.getEffectiveFrom(), version.getCreatedAt());
    }
}
