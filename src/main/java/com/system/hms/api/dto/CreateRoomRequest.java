package com.system.hms.api.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/** Request body for CreateRoomRequest. */
public record CreateRoomRequest(@NotBlank @Size(max = 10) String roomNumber,
                                    @Size(max = 20) String floorLabel,
                                    @Size(max = 20) String note,
                                    @NotNull @Min(1) @Max(40) Integer bedCount,
                                    @DecimalMin("0.00") BigDecimal monthlyRent,
                                    @DecimalMin("0.00") BigDecimal dailyRate,
                                    @DecimalMin("0.00") BigDecimal prorationRate) {
}
