package com.mealmove.payment.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NameMatcherTest {

    @Test
    void matches_exact_case_insensitive() {
        assertTrue(NameMatcher.matches("Abdullahi Shuaibu", "abdullahi shuaibu"));
    }

    @Test
    void matches_surname_first_as_banks_often_return() {
        // Owner registered as "Abdullahi Shuaibu"; bank returns "SHUAIBU ABDULLAHI".
        assertTrue(NameMatcher.matches("Abdullahi Shuaibu", "SHUAIBU ABDULLAHI"));
    }

    @Test
    void matches_despite_diacritics() {
        assertTrue(NameMatcher.matches("Adébáyò Olúwáse\u0301un", "Adebayo Oluwaseun"));
    }

    @Test
    void matches_despite_internal_double_whitespace() {
        assertTrue(NameMatcher.matches("Abdullahi   Shuaibu", "Shuaibu  Abdullahi"));
    }

    @Test
    void matches_punctuation_treated_as_whitespace() {
        assertTrue(NameMatcher.matches("Abdullahi-Shuaibu", "Shuaibu, Abdullahi"));
    }

    @Test
    void does_not_match_different_tokens() {
        assertFalse(NameMatcher.matches("Abdullahi Shuaibu", "John Doe"));
    }

    @Test
    void does_not_match_proper_superset() {
        // Adding a token must not match (the account name has an extra middle name).
        assertFalse(NameMatcher.matches("Abdullahi Shuaibu", "Abdullahi Mohammed Shuaibu"));
    }

    @Test
    void empty_or_null_do_not_match_a_real_name() {
        assertFalse(NameMatcher.matches("Abdullahi Shuaibu", ""));
        assertFalse(NameMatcher.matches("Abdullahi Shuaibu", null));
        assertFalse(NameMatcher.matches(null, "Abdullahi Shuaibu"));
    }

    @Test
    void two_blanks_do_not_match_either() {
        // Guard against the degenerate "" == "" trap - we never want an empty name to pass.
        assertFalse(NameMatcher.matches("", ""));
        assertFalse(NameMatcher.matches(null, null));
    }
}
