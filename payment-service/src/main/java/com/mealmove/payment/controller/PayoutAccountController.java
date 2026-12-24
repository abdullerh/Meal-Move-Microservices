package com.mealmove.payment.controller;

import com.mealmove.payment.dto.AddPayoutAccountRequest;
import com.mealmove.payment.dto.ConfirmPayoutRequest;
import com.mealmove.payment.dto.PayoutAccountResponse;
import com.mealmove.payment.service.PayoutAccountService;
import com.mealmove.payment.service.PayoutConfirmationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * Owner-only payout-account endpoints. VENDOR role is required; the finer-grained OWNER
 * check runs in the service via a vendor-service lookup with the caller's own bearer.
 */
@RestController
@RequestMapping("/api/v1/payouts/accounts")
@RequiredArgsConstructor
public class PayoutAccountController {

    private final PayoutAccountService accountService;
    private final PayoutConfirmationService confirmationService;

    @PostMapping
    @PreAuthorize("hasRole('VENDOR')")
    @ResponseStatus(HttpStatus.CREATED)
    public PayoutAccountResponse submit(@AuthenticationPrincipal Jwt jwt,
                                        @Valid @RequestBody AddPayoutAccountRequest request) {
        UUID callerId = UUID.fromString(jwt.getSubject());
        String fullName = jwt.getClaimAsString("full_name");
        String bearer = "Bearer " + jwt.getTokenValue();
        return accountService.submit(callerId, fullName, bearer, request);
    }

    @GetMapping
    @PreAuthorize("hasRole('VENDOR')")
    public List<PayoutAccountResponse> list(@AuthenticationPrincipal Jwt jwt,
                                             @RequestParam("restaurantId") UUID restaurantId) {
        return accountService.list(restaurantId, "Bearer " + jwt.getTokenValue());
    }

    @PostMapping("/{id}/confirm")
    @PreAuthorize("hasRole('VENDOR')")
    public PayoutAccountResponse confirm(@AuthenticationPrincipal Jwt jwt,
                                         @PathVariable("id") UUID id,
                                         @Valid @RequestBody ConfirmPayoutRequest body) {
        UUID callerId = UUID.fromString(jwt.getSubject());
        String fullName = jwt.getClaimAsString("full_name");
        return confirmationService.confirm(callerId, fullName,
                "Bearer " + jwt.getTokenValue(), id, body);
    }

    @PostMapping("/{id}/resend-code")
    @PreAuthorize("hasRole('VENDOR')")
    public PayoutAccountResponse resend(@AuthenticationPrincipal Jwt jwt,
                                        @PathVariable("id") UUID id) {
        UUID callerId = UUID.fromString(jwt.getSubject());
        String fullName = jwt.getClaimAsString("full_name");
        return confirmationService.resendCode(callerId, fullName,
                "Bearer " + jwt.getTokenValue(), id);
    }

    @PostMapping("/{id}/remove")
    @PreAuthorize("hasRole('VENDOR')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void requestRemoval(@AuthenticationPrincipal Jwt jwt,
                               @PathVariable("id") UUID id) {
        UUID callerId = UUID.fromString(jwt.getSubject());
        accountService.requestRemoval(callerId, "Bearer " + jwt.getTokenValue(), id);
    }

    @PostMapping("/{id}/make-primary")
    @PreAuthorize("hasRole('VENDOR')")
    public PayoutAccountResponse makePrimary(@AuthenticationPrincipal Jwt jwt,
                                             @PathVariable("id") UUID id) {
        return accountService.switchPrimary("Bearer " + jwt.getTokenValue(), id);
    }

    @PostMapping("/{id}/cancel-hold")
    @PreAuthorize("hasRole('VENDOR')")
    public PayoutAccountResponse cancelHoldAsOwner(@AuthenticationPrincipal Jwt jwt,
                                                   @PathVariable("id") UUID id) {
        return confirmationService.cancelHoldByOwner("Bearer " + jwt.getTokenValue(), id);
    }
}
