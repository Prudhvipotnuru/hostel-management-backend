package com.system.hms.api.dto;

import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.UUID;

/** Request body for AssignBedRequest. */
public record AssignBedRequest(@NotNull UUID bedId, @NotNull LocalDate startedOn) {
}
