package com.mealmove.payment.service;

import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * How many kobo of unpaid Meal Move fees the restaurant currently owes. Part 2 ships a
 * zero-returning stub so the split math wires up cleanly; Part 3 replaces this with a
 * ledger lookup that aggregates late-payment fees, rejected-order fees and prior
 * carry-overs minus what we've already recovered on later orders.
 */
@Service
public class VendorDebtService {

    public long getOutstandingDebtKobo(UUID restaurantId) {
        // Part 3 will swap this for a real query.
        return 0L;
    }
}
