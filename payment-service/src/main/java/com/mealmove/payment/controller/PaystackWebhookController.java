package com.mealmove.payment.controller;

import com.mealmove.payment.service.WebhookService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Receives Paystack's server-to-server callback. Paystack signs the raw request body with
 * HMAC-SHA512 of the secret key, so we MUST take the bytes untouched (not deserialise into
 * a POJO, not re-serialise). Any upstream filter that mutates the body would break HMAC.
 *
 * <p>Routed at the gateway as {@code permitAll} - the signature is the only authentication.
 */
@RestController
@RequestMapping("/api/v1/payments/webhooks")
@RequiredArgsConstructor
public class PaystackWebhookController {

    private final WebhookService webhookService;

    @PostMapping("/paystack")
    public ResponseEntity<Void> paystack(@RequestBody byte[] rawBody,
                                          @RequestHeader(value = "x-paystack-signature", required = false) String signature) {
        webhookService.handleWebhook(rawBody, signature);
        return ResponseEntity.ok().build();
    }
}
