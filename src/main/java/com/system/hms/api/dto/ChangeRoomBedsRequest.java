package com.system.hms.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** Request body for ChangeRoomBedsRequest. */
public record ChangeRoomBedsRequest(@NotNull @Min(1) @Max(40) Integer bedCount) {
}
