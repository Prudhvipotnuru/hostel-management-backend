package com.system.hms.api.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/** Request body for moving a resident to another bed. */
public record ChangeRoomRequest(@NotNull UUID bedId, java.math.BigDecimal newMonthlyRent,
                                // NEXT_CYCLE (default) waits for the cycle; SPLIT changes the rate from the move day
                                String rentChange,
                                // a daily stay moves on a new daily rate, not a monthly rent
                                java.math.BigDecimal newDailyRate,
                                // the per-day rate the owner rounded to for the new half
                                java.math.BigDecimal prorationRate,
                                // the per-day rate for the days before the move
                                java.math.BigDecimal oldRate) {
}
