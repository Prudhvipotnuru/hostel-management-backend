package com.system.hms.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

/** Request body for ChangeRentTermsRequest. */
public record ChangeRentTermsRequest(@NotBlank String billingMethod, Integer cycleDay, @NotNull @DecimalMin("0.00") BigDecimal monthlyRent, @NotNull @DecimalMin("0.00") BigDecimal dailyRate) {
}
