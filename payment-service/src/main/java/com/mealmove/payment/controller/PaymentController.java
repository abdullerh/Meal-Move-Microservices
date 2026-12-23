package com.mealmove.payment.controller;

import com.mealmove.payment.dto.InitializePaymentResponse;
import com.mealmove.payment.dto.PaymentStatusResponse;
import com.mealmove.payment.exception.ApiException;
import com.mealmove.payment.service.PaymentService;
import com.mealmove.payment.service.WebhookService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final WebhookService webhookService;

    /**
     * Starts a Paystack transaction for the caller's own order. 409
     * {@code PAYMENT_WINDOW_CLOSING} when less than 2m remain before the order's 20m timeout;
     * 503 {@code PAYMENT_PROVIDER_UNAVAILABLE} when Paystack can't be reached.
     */
    @PostMapping("/orders/{orderId}/initialize")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<InitializePaymentResponse> initialize(@PathVariable UUID orderId,
                                                                 @AuthenticationPrincipal Jwt jwt) {
        UUID callerId = UUID.fromString(jwt.getSubject());
        String email = jwt.getClaimAsString("email");
        if (email == null || email.isBlank()) {
            // Access tokens now carry the email claim (see prerequisites commit). If it's
            // missing, the caller has an old token - have them log in again.
            throw ApiException.forbidden("TOKEN_MISSING_EMAIL",
                    "Please sign in again to continue payment");
        }
        String bearer = "Bearer " + jwt.getTokenValue();
        return ResponseEntity.ok(paymentService.initialize(orderId, callerId, email, bearer));
    }

    /**
     * Customer's post-checkout fallback. Runs the same verify-and-terminalize code path as
     * the webhook, so a dropped webhook doesn't leave the customer staring at a stale
     * PENDING state.
     */
    @GetMapping("/attempts/{reference}/status")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<PaymentStatusResponse> status(@PathVariable String reference,
                                                         @AuthenticationPrincipal Jwt jwt) {
        UUID callerId = UUID.fromString(jwt.getSubject());
        return ResponseEntity.ok(webhookService.verifyOnDemand(reference, callerId));
    }
}
