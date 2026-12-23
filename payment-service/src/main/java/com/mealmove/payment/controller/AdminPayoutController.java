package com.mealmove.payment.controller;

import com.mealmove.payment.dto.ApproveReviewRequest;
import com.mealmove.payment.dto.PayoutAdminReviewResponse;
import com.mealmove.payment.dto.RejectReviewRequest;
import com.mealmove.payment.service.AdminPayoutService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/payouts/reviews")
@RequiredArgsConstructor
public class AdminPayoutController {

    private final AdminPayoutService service;

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','SUPERADMIN')")
    public List<PayoutAdminReviewResponse> listOpen() {
        return service.listOpen();
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAnyRole('ADMIN','SUPERADMIN')")
    public PayoutAdminReviewResponse approve(@AuthenticationPrincipal Jwt jwt,
                                             @PathVariable("id") UUID id,
                                             @Valid @RequestBody ApproveReviewRequest body) {
        return service.approve(UUID.fromString(jwt.getSubject()), id, body);
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAnyRole('ADMIN','SUPERADMIN')")
    public PayoutAdminReviewResponse reject(@AuthenticationPrincipal Jwt jwt,
                                            @PathVariable("id") UUID id,
                                            @Valid @RequestBody RejectReviewRequest body) {
        return service.reject(UUID.fromString(jwt.getSubject()), id, body);
    }
}
