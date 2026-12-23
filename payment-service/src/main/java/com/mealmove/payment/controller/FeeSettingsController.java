package com.mealmove.payment.controller;

import com.mealmove.payment.dto.FeeSettingsResponse;
import com.mealmove.payment.dto.UpdateFeeSettingsRequest;
import com.mealmove.payment.service.FeeSettingsService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/**
 * Paystack split-fee configuration. The gateway already restricts this path to SUPERADMIN
 * and FINANCE; here we additionally lock PATCH down to SUPERADMIN. FINANCE can read the
 * live settings and the full history to audit changes but cannot change them.
 */
@RestController
@RequestMapping("/api/v1/admin/payouts/fees")
@RequiredArgsConstructor
public class FeeSettingsController {

    private final FeeSettingsService service;

    @GetMapping("/current")
    @PreAuthorize("hasAnyRole('SUPERADMIN','FINANCE')")
    public FeeSettingsResponse getCurrent() {
        return service.getCurrent();
    }

    @GetMapping("/history")
    @PreAuthorize("hasAnyRole('SUPERADMIN','FINANCE')")
    public Page<FeeSettingsResponse> getHistory(@RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        return service.getHistory(page, size);
    }

    @PatchMapping("/current")
    @PreAuthorize("hasRole('SUPERADMIN')")
    public FeeSettingsResponse update(@AuthenticationPrincipal Jwt jwt,
                                      @Valid @RequestBody UpdateFeeSettingsRequest body) {
        return service.update(UUID.fromString(jwt.getSubject()), body);
    }
}
