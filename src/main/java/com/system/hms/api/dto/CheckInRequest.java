package com.system.hms.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Request body for CheckInRequest. */
public record CheckInRequest(@NotBlank @Size(max = 100) String fullName,
                                 @NotBlank @Size(max = 20) String phoneNumber,
                                 @Email @Size(max = 254) String email, @NotNull LocalDate joinedOn, UUID bedId,
                                 @NotBlank String billingMethod, Integer cycleDay,
                                 @DecimalMin("0.00") BigDecimal monthlyRent,
                                 @DecimalMin("0.00") BigDecimal dailyRate,
                                 // when billing starts, if different from joinedOn (migration)
                                 LocalDate billingStartOn,
                                 // MONTHLY (default) bills by cycle; DAILY bills days x dailyRate
                                 String billingMode,
                                 // only for DAILY: how many days the stay is booked for
                                 Integer stayDays,
                                 // the amount the owner typed for the first part-month bill
                                 @DecimalMin("0.00") BigDecimal prorationAmount,
                                 // what they already owed before being entered here
                                 @DecimalMin("0.01") BigDecimal openingBalance) {
}
