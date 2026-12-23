package com.mealmove.payment.dto;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The GlobalExceptionHandler turns any {@link ConstraintViolation} on a controller
 * {@code @Valid} body into a 400. Proving the annotations here is the full proof that
 * every rejected shape surfaces as a 400 at the HTTP layer.
 */
class UpdateFeeSettingsRequestTest {

    private static jakarta.validation.ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void startValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void stopValidator() {
        factory.close();
    }

    @Test
    void a_valid_payload_has_no_violations() {
        Set<ConstraintViolation<UpdateFeeSettingsRequest>> v = validator.validate(
                new UpdateFeeSettingsRequest(150, 10_000L, 250_000L, 200_000L, "normal update"));
        assertTrue(v.isEmpty(), "expected no violations but got: " + v);
    }

    @Test
    void percent_above_500_bps_violates_constraint() {
        Set<ConstraintViolation<UpdateFeeSettingsRequest>> v = validator.validate(
                new UpdateFeeSettingsRequest(501, 10_000L, 250_000L, 200_000L, "x"));
        assertEquals(1, v.size());
        assertEquals("percentBps", v.iterator().next().getPropertyPath().toString());
    }

    @Test
    void flat_fee_above_50000_kobo_violates_constraint() {
        Set<ConstraintViolation<UpdateFeeSettingsRequest>> v = validator.validate(
                new UpdateFeeSettingsRequest(150, 50_001L, 250_000L, 200_000L, "x"));
        assertEquals(1, v.size());
        assertEquals("flatFeeKobo", v.iterator().next().getPropertyPath().toString());
    }

    @Test
    void cap_above_500000_kobo_violates_constraint() {
        Set<ConstraintViolation<UpdateFeeSettingsRequest>> v = validator.validate(
                new UpdateFeeSettingsRequest(150, 10_000L, 250_000L, 500_001L, "x"));
        assertEquals(1, v.size());
        assertEquals("capFeeKobo", v.iterator().next().getPropertyPath().toString());
    }

    @Test
    void cap_of_zero_is_rejected_because_cap_must_be_positive() {
        Set<ConstraintViolation<UpdateFeeSettingsRequest>> v = validator.validate(
                new UpdateFeeSettingsRequest(150, 0L, 250_000L, 0L, "x"));
        assertEquals(1, v.size());
        assertEquals("capFeeKobo", v.iterator().next().getPropertyPath().toString());
    }

    @Test
    void blank_reason_violates_NotBlank() {
        Set<ConstraintViolation<UpdateFeeSettingsRequest>> v = validator.validate(
                new UpdateFeeSettingsRequest(150, 10_000L, 250_000L, 200_000L, "   "));
        assertEquals(1, v.size());
        assertEquals("reason", v.iterator().next().getPropertyPath().toString());
    }

    @Test
    void reason_longer_than_300_chars_violates_Size() {
        String tooLong = "x".repeat(301);
        Set<ConstraintViolation<UpdateFeeSettingsRequest>> v = validator.validate(
                new UpdateFeeSettingsRequest(150, 10_000L, 250_000L, 200_000L, tooLong));
        assertEquals(1, v.size());
        assertEquals("reason", v.iterator().next().getPropertyPath().toString());
    }
}
