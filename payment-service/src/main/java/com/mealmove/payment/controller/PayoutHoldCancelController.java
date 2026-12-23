package com.mealmove.payment.controller;

import com.mealmove.payment.dto.PayoutAccountResponse;
import com.mealmove.payment.service.PayoutConfirmationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * Unauthenticated "this wasn't me" cancellation path. The SMS/email link carries a single-use
 * token whose SHA-256 hash is stored on the account. SecurityConfig permits this path so an
 * owner can cancel from a different device without logging in. Rate-limited by the token's
 * hash uniqueness: a wrong token returns 404.
 */
@RestController
@RequestMapping("/api/v1/payouts/cancel-hold")
@RequiredArgsConstructor
public class PayoutHoldCancelController {

    private final PayoutConfirmationService confirmationService;

    @PostMapping("/{token}")
    public PayoutAccountResponse cancelByToken(@PathVariable("token") String token) {
        return confirmationService.cancelHoldByToken(token);
    }
}
