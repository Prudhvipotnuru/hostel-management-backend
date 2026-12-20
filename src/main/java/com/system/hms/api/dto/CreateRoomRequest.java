package com.system.hms.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** Request body for CreateRoomRequest. */
public record CreateRoomRequest(@NotBlank String roomNumber, String floorLabel,
                                    @NotNull @Min(1) @Max(40) Integer bedCount) {
}
