package com.system.hms.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;

/** Request body for CreateHostelRequest. */
public record CreateHostelRequest(@NotBlank String name, String address,
                                      @DecimalMin("0.00") BigDecimal defaultMonthlyRent,
                                      @DecimalMin("0.00") BigDecimal defaultDailyRate) {
}
