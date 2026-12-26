package com.system.hms.api.dto;

import jakarta.validation.constraints.Size;

/** The short label an owner uses to tell rooms apart - "AC", "Non-AC". */
public record RoomNoteRequest(@Size(max = 120) String note) {
}
