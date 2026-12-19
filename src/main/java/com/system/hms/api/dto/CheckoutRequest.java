package com.system.hms.api.dto;

import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;

/** Request body for CheckoutRequest. */
public record CheckoutRequest(@NotNull LocalDate checkedOutOn) {
}
