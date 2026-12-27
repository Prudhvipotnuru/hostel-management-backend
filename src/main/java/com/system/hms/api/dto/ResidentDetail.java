package com.system.hms.api.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Everything the resident profile screen shows, in one typed response.
 *
 * <p>Previously this was a {@code Map<String, Object>} assembled from three
 * queries, so a renamed SQL alias silently produced a missing JSON field and
 * the screen rendered a blank. The record names every field once, and the
 * mapping below fails loudly if a column disappears.
 */
public record ResidentDetail(
        UUID id,
        String fullName,
        String phoneNumber,
        String email,
        String status,
        LocalDate joinedOn,
        LocalDate checkedOutOn,
        UUID bedId,
        String bedLabel,
        String roomNumber,
        String roomNote,
        BigDecimal monthlyRent,
        BigDecimal dailyRate,
        String billingMode,
        String billingMethod,
        Integer cycleDay,
        BigDecimal totalRent,
        BigDecimal totalPaid,
        BigDecimal amountDue,
        BigDecimal rentCredit,
        BigDecimal depositBalance,
        LocalDate nextDueDate,
        int paymentCount,
        int rentRecordCount,
        Long stayDays,
        Long stayMonths) {
}
