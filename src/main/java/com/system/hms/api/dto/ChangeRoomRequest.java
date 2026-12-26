package com.system.hms.api.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/** Request body for moving a resident to another bed. */
public record ChangeRoomRequest(@NotNull UUID bedId, java.math.BigDecimal newMonthlyRent) {
}
