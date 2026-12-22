package com.mealmove.authorization.repository;

import com.mealmove.authorization.enums.RequestStatus;
import com.mealmove.authorization.model.VerificationRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface VerificationRequestRepository extends JpaRepository<VerificationRequest, UUID> {

    /** Admin review queue, oldest first. */
    Page<VerificationRequest> findByStatusOrderByCreatedAtAsc(RequestStatus status, Pageable pageable);

    List<VerificationRequest> findByUserIdOrderByCreatedAtDesc(UUID userId);

    boolean existsByUserIdAndRoleNameAndStatus(UUID userId, String roleName, RequestStatus status);
}
