package com.system.hms.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;

/**
 * Changing a hostel's own details. The three rent defaults affect new check-ins
 * only - a resident already in the hostel keeps the terms he was given.
 */
public record UpdateHostelRequest(@NotBlank String name, String address,
                                  @DecimalMin("0.00") BigDecimal defaultMonthlyRent,
                                  @DecimalMin("0.00") BigDecimal defaultDailyRate,
                                  @DecimalMin("0.00") BigDecimal defaultProrationRate) {
}
