package com.mealmove.payment.service;

import com.mealmove.payment.model.PaymentFeeSettings;
import org.springframework.stereotype.Service;

/**
 * Pure, side-effect-free computation of the split that goes to Paystack. Every number here
 * is kobo (long); the caller converts {@code BigDecimal} order fields with
 * {@link PaymentService#toKoboExact}.
 *
 * <p>Formula (see docs/payment-service-plan.md Part 2):
 * <pre>
 *   estimatedFee    = roundNearest(orderTotal * percentBps / 10000)
 *                   + (orderTotal &gt;= waiveFlatBelowKobo ? flatFeeKobo : 0),
 *                     capped at capFeeKobo
 *   halfFee         = estimatedFee / 2  (integer div; vendor loses the floor, Meal Move
 *                                        eats any extra kobo)
 *   desiredCharge   = platformShare + halfFee + outstandingDebtKobo
 *                     where platformShare = deliveryFee - deliveryDiscount + serviceFee
 *   transactionCharge = min(desiredCharge, orderTotal)
 *   carryOver       = desiredCharge - transactionCharge
 *   vendorShare     = orderTotal - transactionCharge
 * </pre>
 *
 * <p>Meal Move pays the actual Paystack fee ({@code bearer: "account"}); the vendor's share
 * is untouched by Paystack. Any gap between estimated and actual fee is Meal Move's.
 */
@Service
public class SplitCalculator {

    public SplitResult compute(long orderTotalKobo, long platformShareKobo,
                               long outstandingDebtKobo, PaymentFeeSettings fee) {
        if (orderTotalKobo < 0) {
            throw new IllegalArgumentException("orderTotalKobo must be >= 0, got " + orderTotalKobo);
        }
        if (platformShareKobo < 0) {
            throw new IllegalArgumentException("platformShareKobo must be >= 0, got " + platformShareKobo);
        }
        if (outstandingDebtKobo < 0) {
            throw new IllegalArgumentException("outstandingDebtKobo must be >= 0, got " + outstandingDebtKobo);
        }

        long estimatedFee = estimatePaystackFee(orderTotalKobo, fee);
        long halfFee = estimatedFee / 2;
        long desiredCharge = platformShareKobo + halfFee + outstandingDebtKobo;
        long transactionCharge = Math.min(desiredCharge, orderTotalKobo);
        long carryOver = desiredCharge - transactionCharge;
        long vendorShare = orderTotalKobo - transactionCharge;
        return new SplitResult(transactionCharge, estimatedFee, vendorShare, carryOver);
    }

    /** Public for tests: the standalone fee estimate without the rest of the split. */
    public long estimatePaystackFee(long orderTotalKobo, PaymentFeeSettings fee) {
        // Round-half-up on the percentage part so a ₦0.5 kobo residue isn't silently dropped.
        long percentPart = Math.floorDiv(orderTotalKobo * fee.getPercentBps() + 5_000L, 10_000L);
        long flatPart = orderTotalKobo >= fee.getWaiveFlatBelowKobo() ? fee.getFlatFeeKobo() : 0L;
        long raw = percentPart + flatPart;
        return Math.min(raw, fee.getCapFeeKobo());
    }

    public record SplitResult(long transactionChargeKobo, long estimatedFeeKobo,
                              long vendorShareKobo, long carryOverKobo) {}
}
