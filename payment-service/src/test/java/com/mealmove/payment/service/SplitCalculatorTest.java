package com.mealmove.payment.service;

import com.mealmove.payment.model.PaymentFeeSettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SplitCalculatorTest {

    private final SplitCalculator split = new SplitCalculator();

    /** Paystack's late-2026 defaults: 1.5% + ₦100, flat waived below ₦2,500, cap ₦2,000. */
    private PaymentFeeSettings defaults() {
        return PaymentFeeSettings.builder()
                .percentBps(150).flatFeeKobo(10_000L)
                .waiveFlatBelowKobo(250_000L).capFeeKobo(200_000L)
                .build();
    }

    // --- fee estimate math -------------------------------------------------

    @Test
    void fee_estimate_adds_flat_above_the_waive_threshold() {
        // ₦5,000 order: 1.5% = ₦75 (7_500 kobo) + ₦100 flat = ₦175 (17_500 kobo).
        assertEquals(17_500L, split.estimatePaystackFee(500_000L, defaults()));
    }

    @Test
    void fee_estimate_skips_flat_below_the_waive_threshold() {
        // ₦2,000 order: 1.5% = ₦30 (3_000 kobo). Flat skipped because ₦2,000 < ₦2,500.
        assertEquals(3_000L, split.estimatePaystackFee(200_000L, defaults()));
    }

    @Test
    void fee_estimate_is_capped_so_a_big_order_never_pays_more_than_the_cap() {
        // ₦200,000 order: 1.5% = ₦3,000 + ₦100 = ₦3,100 raw, capped at ₦2,000 = 200_000 kobo.
        assertEquals(200_000L, split.estimatePaystackFee(20_000_000L, defaults()));
    }

    // --- split math --------------------------------------------------------

    @Test
    void base_case_vendor_gets_order_total_minus_platform_share_minus_half_estimated_fee() {
        // Order ₦10,000. Delivery ₦500, discount ₦0, service ₦100 -> platform ₦600 (60_000 kobo).
        // Fee est: 1.5% of ₦10,000 = ₦150 + ₦100 flat = ₦250 (25_000 kobo). Half = 12_500 kobo.
        // transaction_charge = 60_000 + 12_500 + 0 = 72_500 kobo.
        // vendor = 1_000_000 - 72_500 = 927_500 kobo. carry = 0.
        SplitCalculator.SplitResult r = split.compute(1_000_000L, 60_000L, 0L, defaults());
        assertEquals(25_000L, r.estimatedFeeKobo());
        assertEquals(72_500L, r.transactionChargeKobo());
        assertEquals(927_500L, r.vendorShareKobo());
        assertEquals(0L, r.carryOverKobo());
    }

    @Test
    void outstanding_debt_rides_along_in_transaction_charge() {
        // Same order as above, but restaurant owes ₦200 (20_000 kobo) from a past rejected order.
        // transaction_charge = 60_000 + 12_500 + 20_000 = 92_500. vendor = 907_500. carry = 0.
        SplitCalculator.SplitResult r = split.compute(1_000_000L, 60_000L, 20_000L, defaults());
        assertEquals(92_500L, r.transactionChargeKobo());
        assertEquals(907_500L, r.vendorShareKobo());
        assertEquals(0L, r.carryOverKobo());
    }

    @Test
    void transaction_charge_is_capped_at_order_total_and_overflow_becomes_carry_over() {
        // Order ₦500 (50_000 kobo), platform ₦300 (30_000 kobo). Flat waived (₦500 < ₦2,500).
        // Fee est = round(50_000 * 150 / 10_000) = 750 kobo. Half (floor) = 375.
        // Debt ₦600 (60_000 kobo) pushes desired past the order total:
        // desired = 30_000 + 375 + 60_000 = 90_375 kobo. Cap at 50_000. carry = 40_375. vendor = 0.
        SplitCalculator.SplitResult r = split.compute(50_000L, 30_000L, 60_000L, defaults());
        assertEquals(50_000L, r.transactionChargeKobo());
        assertEquals(0L, r.vendorShareKobo());
        assertEquals(40_375L, r.carryOverKobo());
    }

    @Test
    void large_order_capped_fee_vendor_and_meal_move_net_add_up_to_order_total_minus_fee() {
        // ₦200,000 order. The fee at this size would be 1.5% + ₦100 = ₦3,100, but the cap
        // clips it to ₦2,000 (200_000 kobo). The split still flows through: Meal Move keeps
        // transaction_charge off the top and pays the actual Paystack fee from its balance
        // (bearer: "account"), so its net is transaction_charge − actual_fee. Vendor's take
        // is untouched by Paystack.
        //
        // Note: ₦100,000 orders DON'T hit the cap with these settings - the cap kicks in at
        // roughly ₦126,667. ₦200,000 is used here so the capped branch is covered.
        //
        // Delivery ₦1,500, discount ₦0, service ₦400 -> platform ₦1,900 (190_000 kobo).
        // halfFee = 200_000 / 2 = 100_000. desired = 190_000 + 100_000 = 290_000.
        // transactionCharge = 290_000 (< order total 20_000_000). vendor = 19_710_000.
        // Assuming actualFee == estimatedFee, Meal Move net = 290_000 - 200_000 = 90_000.
        SplitCalculator.SplitResult r = split.compute(20_000_000L, 190_000L, 0L, defaults());
        assertEquals(200_000L, r.estimatedFeeKobo(), "fee caps at ₦2,000");
        assertEquals(290_000L, r.transactionChargeKobo());
        assertEquals(19_710_000L, r.vendorShareKobo());
        assertEquals(0L, r.carryOverKobo());

        // Conservation check: vendor + mealMoveNet + paystackFee = orderTotal.
        long mealMoveNetWhenFeeMatches = r.transactionChargeKobo() - r.estimatedFeeKobo();
        assertEquals(90_000L, mealMoveNetWhenFeeMatches);
        assertEquals(20_000_000L,
                r.vendorShareKobo() + mealMoveNetWhenFeeMatches + r.estimatedFeeKobo());
    }

    @Test
    void half_fee_floors_so_an_odd_fee_leaves_the_odd_kobo_with_meal_move() {
        // Build a fee settings that produces an odd estimated fee. percent=0, flat=1_001 kobo,
        // waive below ₦1 (always include), cap big.
        PaymentFeeSettings odd = PaymentFeeSettings.builder()
                .percentBps(0).flatFeeKobo(1_001L)
                .waiveFlatBelowKobo(0L).capFeeKobo(1_000_000L).build();
        // Order ₦10. estFee = 1_001 kobo. Half (floor) = 500 kobo. Platform 0. Debt 0.
        // transaction_charge = 500. vendor = 1_000 - 500 = 500. Meal Move eats the 501-500 = 1
        // extra kobo at verify time (bearer: "account" means it pays the full 1_001 fee).
        SplitCalculator.SplitResult r = split.compute(1_000L, 0L, 0L, odd);
        assertEquals(1_001L, r.estimatedFeeKobo());
        assertEquals(500L, r.transactionChargeKobo());
        assertEquals(500L, r.vendorShareKobo());
    }

    @Test
    void negative_inputs_fail_fast_because_they_point_at_an_upstream_bug() {
        assertThrows(IllegalArgumentException.class,
                () -> split.compute(-1L, 0L, 0L, defaults()));
        assertThrows(IllegalArgumentException.class,
                () -> split.compute(100L, -1L, 0L, defaults()));
        assertThrows(IllegalArgumentException.class,
                () -> split.compute(100L, 0L, -1L, defaults()));
    }
}
