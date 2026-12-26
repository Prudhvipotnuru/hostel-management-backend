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
                        effective_from = ?, effective_to = NULL
                    WHERE id = ?
                    """, monthlyRent, Proration.derivedRate(monthlyRent), billingMethod, cycleDay, from, id);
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
                  (hostel_id, resident_id, monthly_rent, daily_rate, billing_method, cycle_day, effective_from)
                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, residentId, monthlyRent, Proration.derivedRate(monthlyRent),
                billingMethod, cycleDay, from);
    }
}
