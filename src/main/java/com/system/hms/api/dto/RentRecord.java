package com.system.hms.api.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One rent record as the dues screen shows it.
 *
 * <p>Dates are {@link LocalDate}, so they serialise as {@code "2026-01-31"}
 * rather than the driver's timestamp form. That makes every endpoint agree on
 * how a date looks.
 */
public record RentRecord(
        UUID id,
        UUID residentId,
        String residentName,
        LocalDate periodStart,
        LocalDate periodEnd,
        LocalDate dueDate,
        String recordType,
        // what kind of adjustment or split this is, when the record carries one
        String kind,
        BigDecimal amount,
        BigDecimal amountPaid,
        BigDecimal outstanding,
        String status,
        // when the row was written, so same-day events can be ordered by time
        java.time.OffsetDateTime createdAt) {
}
