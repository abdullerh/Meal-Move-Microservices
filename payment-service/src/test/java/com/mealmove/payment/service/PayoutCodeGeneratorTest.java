package com.mealmove.payment.service;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;

import static org.junit.jupiter.api.Assertions.*;

class PayoutCodeGeneratorTest {

    @Test
    void generates_six_digits_zero_padded_and_hashes_with_sha256() {
        PayoutCodeGenerator.Generated g = new PayoutCodeGenerator(new DeterministicRandom(42))
                .generate();

        assertEquals(6, g.code().length());
        assertTrue(g.code().chars().allMatch(Character::isDigit));
        assertEquals(64, g.codeHash().length()); // SHA-256 hex length
        assertEquals(PayoutCodeGenerator.sha256(g.code()), g.codeHash());
    }

    @Test
    void hash_of_same_code_is_stable() {
        String code = "012345";
        assertEquals(PayoutCodeGenerator.sha256(code), PayoutCodeGenerator.sha256(code));
    }

    @Test
    void hash_of_different_codes_differs() {
        assertNotEquals(PayoutCodeGenerator.sha256("000000"), PayoutCodeGenerator.sha256("000001"));
    }

    private static final class DeterministicRandom extends SecureRandom {
        private final int fixedBound;
        private DeterministicRandom(int fixedBound) { this.fixedBound = fixedBound; }
        @Override public int nextInt(int bound) { return fixedBound; }
    }
}
