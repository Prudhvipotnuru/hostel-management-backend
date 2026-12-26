package com.system.hms.rent;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * What a part-month costs.
 *
 * <p>The per-day figure is monthly / 30 - a fixed 30, not the real days in the
 * month, so an owner can say "₹200 a day" and it holds in February too. The
 * owner may override the rate for one bill; that override lives on the record,
 * never on the resident, so the next proration derives the rate again.
 */
public final class Proration {

    /** The standard month used to derive a daily figure from a monthly fee. */
    public static final int BASE_DAYS = 30;

    private Proration() {
    }

    /** monthlyRent / 30, rounded to 2 decimals. */
    public static BigDecimal derivedRate(BigDecimal monthlyRent) {
        if (monthlyRent == null) return BigDecimal.ZERO;
        return monthlyRent.divide(BigDecimal.valueOf(BASE_DAYS), 2, RoundingMode.HALF_UP);
    }

    /** amount for the days, using the owner's rate when he set one. */
    public static BigDecimal amount(BigDecimal monthlyRent, BigDecimal overrideRate, long days) {
        BigDecimal rate = overrideRate != null ? overrideRate : derivedRate(monthlyRent);
        return rate.multiply(BigDecimal.valueOf(days)).setScale(2, RoundingMode.HALF_UP);
    }
}
