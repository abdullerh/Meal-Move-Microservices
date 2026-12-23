package com.mealmove.payment.service;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Compares a person's name against a bank-resolved account name as an order-independent
 * word set. Nigerian banks often return the surname first (e.g. "SHUAIBU ABDULLAHI" for
 * someone registered as "Abdullahi Shuaibu") and may use different diacritics or
 * extra whitespace. Both sides are normalised to lowercase ASCII words and compared as
 * {@link Set}s.
 */
public final class NameMatcher {

    private NameMatcher() {}

    public static boolean matches(String owner, String bankResolved) {
        Set<String> a = tokenSet(owner);
        Set<String> b = tokenSet(bankResolved);
        if (a.isEmpty() || b.isEmpty()) return false;
        return a.equals(b);
    }

    static Set<String> tokenSet(String raw) {
        if (raw == null) return Set.of();
        String decomposed = Normalizer.normalize(raw, Normalizer.Form.NFKD);
        String stripped = decomposed.replaceAll("\\p{M}+", "");
        String lower = stripped.toLowerCase();
        String cleaned = lower.replaceAll("[^a-z\\s]", " ");
        String[] parts = cleaned.trim().split("\\s+");
        if (parts.length == 1 && parts[0].isEmpty()) return Set.of();
        return new HashSet<>(Arrays.asList(parts));
    }
}
