package com.system.hms.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Request body for CheckInRequest. */
public record CheckInRequest(@NotBlank String fullName, @NotBlank String phoneNumber,
                                 @Email String email, @NotNull LocalDate joinedOn, UUID bedId,
                                 @NotBlank String billingMethod, Integer cycleDay,
                                 @DecimalMin("0.00") BigDecimal monthlyRent,
                                 @DecimalMin("0.00") BigDecimal dailyRate,
                                 // when billing starts, if different from joinedOn (migration)
                                 LocalDate billingStartOn,
                                 // what they already owed before being entered here
                                 @DecimalMin("0.01") BigDecimal openingBalance) {
}
