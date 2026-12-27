package com.system.hms.rent;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Writes a resident's new rent from a date that is not today - the next cycle
 * boundary. The current period is already billed and is never rewritten.
 *
 * <p>Two changes can land on the same boundary (a room change, then the room's
 * rates applied to its residents). {@code resident_rent_terms} is unique on
 * (resident_id, effective_from), so a term that has not started yet is replaced
 * rather than stacked on top of.
 */
@Component
public class RentTermsWriter {

    private final JdbcTemplate jdbc;

    public RentTermsWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public UUID scheduleNewRent(UUID hostelId, UUID residentId, LocalDate from,
                                BigDecimal monthlyRent, String billingMethod, int cycleDay) {
        return scheduleNewRent(hostelId, residentId, from, monthlyRent, null, billingMethod, cycleDay, "MONTHLY");
    }

    /**
     * @param dailyRate   the per-day rate to store, or null to derive monthly / 30
     * @param billingMode MONTHLY or DAILY - a daily stay must not turn monthly
     */
    public UUID scheduleNewRent(UUID hostelId, UUID residentId, LocalDate from,
                                BigDecimal monthlyRent, BigDecimal dailyRate,
                                String billingMethod, int cycleDay, String billingMode) {
        BigDecimal rate = dailyRate != null && dailyRate.signum() > 0
                ? dailyRate
                : (monthlyRent == null ? null : Proration.derivedRate(monthlyRent));
        // a term that has not started yet is re-dated rather than replaced: a
        // billed record may point at it (a cycle that began today), and deleting
        // it would break that reference
        java.util.List<UUID> upcoming = jdbc.queryForList("""
                SELECT id FROM resident_rent_terms
                WHERE resident_id = ? AND hostel_id = ? AND effective_from >= ?
                ORDER BY effective_from LIMIT 1
                """, UUID.class, residentId, hostelId, from);

        if (!upcoming.isEmpty()) {
            UUID id = upcoming.get(0);
            jdbc.update("""
                    UPDATE resident_rent_terms
                    SET monthly_rent = ?, daily_rate = ?, billing_method = ?, cycle_day = ?,
                        billing_mode = ?, effective_from = ?, effective_to = NULL
                    WHERE id = ?
                    """, monthlyRent, rate, billingMethod, cycleDay, billingMode, from, id);
            // anything still open before `from` ends the day before it starts
            jdbc.update("""
                    UPDATE resident_rent_terms SET effective_to = ?
                    WHERE resident_id = ? AND hostel_id = ? AND effective_to IS NULL
                      AND id <> ? AND effective_from < ?
                    """, from.minusDays(1), residentId, hostelId, id, from);
            return id;
        }

        jdbc.update("UPDATE resident_rent_terms SET effective_to = ? WHERE resident_id = ? AND hostel_id = ? AND effective_to IS NULL",
                from.minusDays(1), residentId, hostelId);
        return jdbc.queryForObject("""
                INSERT INTO resident_rent_terms
                  (hostel_id, resident_id, monthly_rent, daily_rate, billing_method, cycle_day, effective_from, billing_mode)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, residentId, monthlyRent, rate,
                billingMethod, cycleDay, from, billingMode);
    }
}
