package com.mealmove.payment.service;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

/**
 * Generates a 6-digit owner-confirmation code and its SHA-256 hash. The raw code is sent by
 * SMS only and never persisted; the hash is stored on the confirmation row.
 */
@Component
public final class PayoutCodeGenerator {

    private final SecureRandom random;

    public PayoutCodeGenerator(SecureRandom random) {
        this.random = random;
    }

    public Generated generate() {
        int n = random.nextInt(1_000_000);
        String code = String.format("%06d", n);
        return new Generated(code, sha256(code));
    }

    /** Used by approve/reject to compare against a stored hash, and by cancel-token hashing. */
    public static String sha256(String code) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(code.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 not available", impossible);
        }
    }

    public record Generated(String code, String codeHash) {}
}
