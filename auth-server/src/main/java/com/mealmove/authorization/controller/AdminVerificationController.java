package com.mealmove.authorization.controller;

import com.mealmove.authorization.dto.request.ApproveRequest;
import com.mealmove.authorization.dto.request.RejectRequest;
import com.mealmove.authorization.dto.response.VerificationRequestResponse;
import com.mealmove.authorization.service.VerificationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/**
 * Admin-facing review queue. /api/v1/admin/** is already restricted to ADMIN at the security-filter
 * level (see SecurityConfig); @PreAuthorize here is defence in depth, not the only check.
 */
@RestController
@RequestMapping("/api/v1/admin/verification")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
public class AdminVerificationController {

    private final VerificationService verificationService;

    @GetMapping("/pending")
    public Page<VerificationRequestResponse> pending(@PageableDefault(size = 20) Pageable pageable) {
        return verificationService.pendingQueue(pageable);
    }

    @PostMapping("/{requestId}/approve")
    public VerificationRequestResponse approve(@AuthenticationPrincipal Jwt jwt,
                                               @PathVariable UUID requestId,
                                               @Valid @RequestBody ApproveRequest request) {
        return verificationService.approve(UUID.fromString(jwt.getSubject()), requestId, request);
    }

    @PostMapping("/{requestId}/reject")
    public VerificationRequestResponse reject(@AuthenticationPrincipal Jwt jwt,
                                              @PathVariable UUID requestId,
                                              @Valid @RequestBody RejectRequest request) {
        return verificationService.reject(UUID.fromString(jwt.getSubject()), requestId, request);
    }
}