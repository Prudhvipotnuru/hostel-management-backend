package com.system.hms.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Request body for PaymentRequest. */
public record PaymentRequest(@NotNull UUID residentId, @NotNull @DecimalMin(value = "0.01") BigDecimal amount,
                                 @NotNull LocalDate paymentDate, @NotBlank String method,
                                 String referenceNumber, String note) {
}
