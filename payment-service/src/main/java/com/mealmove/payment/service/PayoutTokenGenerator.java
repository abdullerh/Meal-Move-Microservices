package com.mealmove.payment.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Generates single-use cancel-hold tokens: 32 random bytes rendered as url-safe base64 (43
 * printable chars). Short enough to fit in an SMS alongside the restaurant name; long enough
 * (256 bits of entropy) that a token can't be guessed. Only the SHA-256 hash is stored.
 */
@Component
@RequiredArgsConstructor
public class PayoutTokenGenerator {

    private static final int BYTES = 32;
    private final SecureRandom random;

    public Generated generate() {
        byte[] raw = new byte[BYTES];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        return new Generated(token, PayoutCodeGenerator.sha256(token));
    }

    public record Generated(String token, String tokenHash) {}
}
