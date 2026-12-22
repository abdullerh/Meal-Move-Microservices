package com.mealmove.order.service;

import java.math.BigDecimal;

/** The fee_bands table is set up so one band always matches; this fires only if an admin
 *  somehow left a gap (e.g. deleted the open-ended tail band). 409 PRICING_MISCONFIGURED. */
public class NoFeeBandMatchedException extends RuntimeException {
    public NoFeeBandMatchedException(BigDecimal distanceKm) {
        super("No fee band covers " + distanceKm + " km. The fee table is misconfigured.");
    }
}
