package com.system.hms.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;

/** Request body for DepositRequest. */
public record DepositRequest(@NotBlank String transactionType, @NotNull @DecimalMin(value = "0.01") BigDecimal amount,
                                 @NotNull LocalDate transactionDate, String reason) {
}
