package com.system.hms.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;

/** What a resident already owed before they were entered into the system. */
public record OpeningBalanceRequest(
        @NotNull @DecimalMin(value = "0.01", message = "Opening balance must be greater than zero")
        BigDecimal amount,
        LocalDate asOf,
        String note) {
}
