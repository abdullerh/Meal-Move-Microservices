package com.mealmove.authorization.service.impl;

import com.mealmove.authorization.dto.*;
import com.mealmove.authorization.dto.request.ApproveRequest;
import com.mealmove.authorization.dto.request.RejectRequest;
import com.mealmove.authorization.dto.request.SubmitVerificationRequest;
import com.mealmove.authorization.dto.response.VerificationRequestResponse;
import com.mealmove.authorization.enums.AgreementType;
import com.mealmove.authorization.enums.AuditAction;
import com.mealmove.authorization.enums.RequestStatus;
import com.mealmove.authorization.enums.DocumentType;
import com.mealmove.authorization.enums.RoleName;
import com.mealmove.authorization.enums.VehicleType;
import com.mealmove.authorization.event.AuthEventPublisher;
import com.mealmove.authorization.event.UserRoleChangedEvent;
import com.mealmove.authorization.exception.ApiException;
import com.mealmove.authorization.model.*;
import com.mealmove.authorization.repository.*;
import com.mealmove.authorization.service.VerificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class VerificationServiceImpl implements VerificationService {

    private final VerificationRequestRepository verificationRequestRepository;
    private final AgreementVersionRepository agreementVersionRepository;
    private final AgreementAcceptanceRepository agreementAcceptanceRepository;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final RoleAuditLogRepository roleAuditLogRepository;
    private final AuthEventPublisher eventPublisher;

    @Override
    @Transactional
    public VerificationRequestResponse submit(UUID userId, SubmitVerificationRequest request, ClientInfo client) {
        if (request.role() != RoleName.VENDOR && request.role() != RoleName.RIDER) {
            throw ApiException.badRequest("INVALID_ROLE", "You can only apply for VENDOR or RIDER");
        }
        validateVehicleType(request);

        if (verificationRequestRepository.existsByUserIdAndRoleNameAndStatus(
                userId, request.role().name(), RequestStatus.PENDING)) {
            throw ApiException.conflict("APPLICATION_PENDING",
                    "You already have a pending application for this role");
        }

        User user = userRepository.getReferenceById(userId);
        Role role = roleRepository.findById(request.role().name())
                .orElseThrow(() -> new IllegalStateException(request.role() + " role missing - check the Flyway seed"));

        AgreementType agreementType = request.role() == RoleName.VENDOR
                ? AgreementType.VENDOR_TERMS : AgreementType.RIDER_TERMS;
        AgreementVersion current = agreementVersionRepository
                .findFirstByAgreementTypeAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                        agreementType, Instant.now())
                .orElseThrow(() -> new IllegalStateException("No effective " + agreementType + " on file"));

        if (!current.getHash().equals(request.agreementVersionHash())) {
            throw ApiException.conflict("AGREEMENT_OUTDATED",
                    "The terms have changed since you loaded them. Please review and accept the latest version.");
        }

        if (!agreementAcceptanceRepository.existsByUserIdAndAgreementVersionHash(userId, current.getHash())) {
            agreementAcceptanceRepository.save(AgreementAcceptance.builder()
                    .user(user)
                    .agreementVersion(current)
                    .ipAddress(client.ipAddress())
                    .deviceInfo(client.userAgent())
                    .build());
        }

        VerificationRequest verificationRequest =
                new VerificationRequest(user, role, request.requestedLevel(), request.vehicleType());
        for (DocumentRef doc : request.documents()) {
            verificationRequest.addDocument(VerificationDocument.builder()
                    .docType(doc.docType())
                    .storageKey(doc.storageKey())
                    .contentType(doc.contentType())
                    .sizeBytes(doc.sizeBytes())
                    .sha256(doc.sha256())
                    .build());
        }

        return VerificationRequestResponse.from(verificationRequestRepository.save(verificationRequest));
    }

    @Override
    @Transactional(readOnly = true)
    public List<VerificationRequestResponse> myRequests(UUID userId) {
        return verificationRequestRepository.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(VerificationRequestResponse::from)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Page<VerificationRequestResponse> pendingQueue(Pageable pageable) {
        return verificationRequestRepository.findByStatusOrderByCreatedAtAsc(RequestStatus.PENDING, pageable)
                .map(VerificationRequestResponse::from);
    }

    @Override
    @Transactional
    public VerificationRequestResponse approve(UUID adminId, UUID requestId, ApproveRequest request) {
        VerificationRequest verificationRequest = loadRequest(requestId);
        User applicant = verificationRequest.getUser();
        Role role = verificationRequest.getRole();

        // Defense in depth: the applicant must have accepted the CURRENT terms for this role,
        // even though submit() already checked it at application time.
        AgreementType agreementType = role.getName().equals(RoleName.VENDOR.name())
                ? AgreementType.VENDOR_TERMS : AgreementType.RIDER_TERMS;
        AgreementVersion current = agreementVersionRepository
                .findFirstByAgreementTypeAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                        agreementType, Instant.now())
                .orElseThrow(() -> new IllegalStateException("No effective " + agreementType + " on file"));
        if (!agreementAcceptanceRepository.existsByUserIdAndAgreementVersionHash(
                applicant.getId(), current.getHash())) {
            throw ApiException.conflict("AGREEMENT_NOT_ACCEPTED",
                    "The applicant has not accepted the current terms");
        }

        Instant now = Instant.now();
        verificationRequest.approve(adminId, request.grantedLevel(), request.notes(), now);

        String reason = "VERIFICATION_APPROVED:" + verificationRequest.getId();
        applicant.grantRole(role, adminId, reason);
        roleAuditLogRepository.save(RoleAuditLog.builder()
                .userId(applicant.getId())
                .roleName(role.getName())
                .action(AuditAction.GRANTED)
                .performedBy(adminId)
                .reason(reason)
                .build());

        eventPublisher.publish(new UserRoleChangedEvent(
                applicant.getId(), role.getName(), AuditAction.GRANTED, adminId, reason,
                request.grantedLevel().name(), now));

        return VerificationRequestResponse.from(verificationRequest);
    }

    @Override
    @Transactional
    public VerificationRequestResponse reject(UUID adminId, UUID requestId, RejectRequest request) {
        VerificationRequest verificationRequest = loadRequest(requestId);
        verificationRequest.reject(adminId, request.reason(), Instant.now());
        return VerificationRequestResponse.from(verificationRequest);
    }

    /**
     * RIDER must choose a vehicle type; VENDOR must not. Only a CAR rider must include a driver's
     * licence - a motorcycle or bicycle rider just needs the national ID everyone already provides.
     */
    private static void validateVehicleType(SubmitVerificationRequest request) {
        if (request.role() == RoleName.RIDER) {
            if (request.vehicleType() == null) {
                throw ApiException.badRequest("VEHICLE_TYPE_REQUIRED",
                        "Select a vehicle type to apply as a rider");
            }
            boolean needsLicence = request.vehicleType() == VehicleType.CAR;
            boolean hasLicence = request.documents().stream()
                    .anyMatch(d -> d.docType() == DocumentType.DRIVERS_LICENCE);
            if (needsLicence && !hasLicence) {
                throw ApiException.badRequest("DRIVERS_LICENCE_REQUIRED",
                        "A driver's licence is required for car riders");
            }
        } else if (request.vehicleType() != null) {
            throw ApiException.badRequest("VEHICLE_TYPE_NOT_APPLICABLE",
                    "Vehicle type only applies to rider applications");
        }
    }

    private VerificationRequest loadRequest(UUID requestId) {
        return verificationRequestRepository.findById(requestId)
                .orElseThrow(() -> ApiException.notFound("REQUEST_NOT_FOUND", "Application not found"));
    }
}
