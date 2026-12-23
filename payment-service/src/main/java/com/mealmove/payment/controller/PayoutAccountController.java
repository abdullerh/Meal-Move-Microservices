package com.mealmove.payment.controller;

import com.mealmove.payment.dto.AddPayoutAccountRequest;
import com.mealmove.payment.dto.PayoutAccountResponse;
import com.mealmove.payment.service.PayoutAccountService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * Owner-only payout-account endpoints. VENDOR role is required; the finer-grained
 * "you must be the restaurant OWNER" check runs in {@link PayoutAccountService} via a
 * vendor-service lookup with the caller's own bearer.
 */
@RestController
@RequestMapping("/api/v1/payouts/accounts")
@RequiredArgsConstructor
public class PayoutAccountController {

    private final PayoutAccountService service;

    @PostMapping
    @PreAuthorize("hasRole('VENDOR')")
    @ResponseStatus(HttpStatus.CREATED)
    public PayoutAccountResponse submit(@AuthenticationPrincipal Jwt jwt,
                                        @Valid @RequestBody AddPayoutAccountRequest request) {
        UUID callerId = UUID.fromString(jwt.getSubject());
        String fullName = jwt.getClaimAsString("full_name");
        String bearer = "Bearer " + jwt.getTokenValue();
        return service.submit(callerId, fullName, bearer, request);
    }

    @GetMapping
    @PreAuthorize("hasRole('VENDOR')")
    public List<PayoutAccountResponse> list(@AuthenticationPrincipal Jwt jwt,
                                             @RequestParam("restaurantId") UUID restaurantId) {
        String bearer = "Bearer " + jwt.getTokenValue();
        return service.list(restaurantId, bearer);
    }
}
