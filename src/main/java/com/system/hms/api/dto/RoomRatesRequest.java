package com.system.hms.api.dto;

import jakarta.validation.constraints.DecimalMin;

import java.math.BigDecimal;

/**
 * A room's own rent. Null clears it, which means the room falls back to the
 * hostel default again.
 */
public record RoomRatesRequest(@DecimalMin("0.00") BigDecimal monthlyRent,
                               @DecimalMin("0.00") BigDecimal dailyRate,
                               Boolean applyToResidents,
                               // NEXT_CYCLE (default) or SPLIT - the same choice a room move offers
                               String rentChange,
                               // the per-day rate the owner rounded to, for the new part of a split
                               java.math.BigDecimal prorationRate,
                               // per-resident per-day rate for the days before today, if the
                               // owner changed one (residentId -> rate)
                               java.util.Map<String, java.math.BigDecimal> oldRates) {
}
