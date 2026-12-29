package com.system.hms.rent;

import tools.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class RentRecordService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public RentRecordService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public void createInitialRecords(UUID hostelId, UUID residentId, UUID termsId, LocalDate joinedOn,
                                     String billingMethod, int cycleDay, BigDecimal monthlyRent,
                                     BigDecimal dailyRate, BigDecimal openingBalance) {
        createInitialRecords(hostelId, residentId, termsId, joinedOn, billingMethod, cycleDay,
                monthlyRent, dailyRate, openingBalance, null);
    }

    /**
     * @param prorationAmount the amount the owner typed for this first part-month
     *                        bill, or null to use the formula. It is a one-off
     *                        rounding of this bill, never a new rate.
     */
    public void createInitialRecords(UUID hostelId, UUID residentId, UUID termsId, LocalDate joinedOn,
                                     String billingMethod, int cycleDay, BigDecimal monthlyRent,
                                     BigDecimal dailyRate, BigDecimal openingBalance,
                                     BigDecimal prorationAmount) {
        // A resident who existed before the system did starts with what they
        // already owed, dated at the cutover. It is a normal charge, so every
        // balance in the app picks it up without a special case.
        if (openingBalance != null && openingBalance.signum() > 0) {
            insertRecord(hostelId, residentId, termsId, joinedOn, joinedOn, joinedOn, openingBalance,
                    "OPENING_BALANCE", Map.of("source", "migration"));
        }
        LocalDate upcomingCycle = cycleBoundaryOnOrAfter(joinedOn, cycleDay);
        LocalDate firstFullCycleStart;
        if (upcomingCycle.equals(joinedOn)) {
            firstFullCycleStart = joinedOn;
        } else {
            long days = ChronoUnit.DAYS.between(joinedOn, upcomingCycle);
            BigDecimal derived = Proration.derivedRate(monthlyRent);
            // the rate the owner typed at check-in wins for this bill; it is not
            // stored on the resident, so the next proration derives it again
            BigDecimal rateUsed = dailyRate != null && dailyRate.signum() > 0 ? dailyRate : derived;
            BigDecimal calculated = Proration.amount(monthlyRent, rateUsed, days);
            boolean adjusted = prorationAmount != null && prorationAmount.compareTo(calculated) != 0;
            BigDecimal prorated = adjusted ? prorationAmount.setScale(2, RoundingMode.HALF_UP) : calculated;
            Map<String, Object> prorationDetails = new java.util.LinkedHashMap<>();
            prorationDetails.put("monthlyRent", monthlyRent);
            prorationDetails.put("baseDays", Proration.BASE_DAYS);
            prorationDetails.put("derivedRate", derived);
            prorationDetails.put("rateUsed", rateUsed);
            prorationDetails.put("overridden", !rateUsed.equals(derived));
            prorationDetails.put("days", days);
            prorationDetails.put("formula", "monthlyRent / 30 * days");
            prorationDetails.put("calculated", calculated);
            if (adjusted) {
                prorationDetails.put("adjusted", true);
                prorationDetails.put("adjustedFrom", calculated);
            }
            insertRecord(hostelId, residentId, termsId, joinedOn, upcomingCycle, joinedOn, prorated,
                    "PRORATION", prorationDetails);
            firstFullCycleStart = upcomingCycle;
        }

        LocalDate firstFullCycleEnd = nextCycleBoundary(firstFullCycleStart, cycleDay);
        insertRecord(hostelId, residentId, termsId, firstFullCycleStart, firstFullCycleEnd, joinedOn, monthlyRent,
                "CYCLE_RENT", Map.of("monthlyRent", monthlyRent, "billingMethod", billingMethod));
    }

    @Transactional
    public void generateForActiveResidents(LocalDate today) {
        var residents = jdbc.query("""
                SELECT r.id AS resident_id, r.hostel_id, MAX(rr.period_end) AS next_period_start
                FROM residents r
                LEFT JOIN rent_records rr ON rr.resident_id = r.id AND rr.hostel_id = r.hostel_id
                WHERE r.status = 'ACTIVE'
                  AND NOT EXISTS (SELECT 1 FROM resident_rent_terms t
                                  WHERE t.resident_id = r.id AND t.effective_to IS NULL
                                    AND t.billing_mode = 'DAILY')
                GROUP BY r.id, r.hostel_id
                HAVING MAX(rr.period_end) IS NOT NULL
                """, (rs, rowNum) -> new ResidentCycle(
                rs.getObject("resident_id", UUID.class),
                rs.getObject("hostel_id", UUID.class),
                rs.getObject("next_period_start", LocalDate.class)));

        for (ResidentCycle cycle : residents) {
            LocalDate periodStart = cycle.nextPeriodStart();
            while (!periodStart.isAfter(today)) {
                RentTerms terms = termsFor(cycle.residentId(), cycle.hostelId(), periodStart);
                LocalDate periodEnd = nextCycleBoundary(periodStart, terms.cycleDay());
                boolean startsOnCycleDay = cycleBoundaryOnOrAfter(periodStart, terms.cycleDay()).equals(periodStart);
                long days = ChronoUnit.DAYS.between(periodStart, periodEnd);
                BigDecimal derivedRate = Proration.derivedRate(terms.monthlyRent());
                BigDecimal amount = startsOnCycleDay
                        ? terms.monthlyRent()
                        : Proration.amount(terms.monthlyRent(), null, days);
                String type = startsOnCycleDay ? "CYCLE_RENT" : "PRORATION";
                Map<String, Object> details = startsOnCycleDay
                        ? Map.of("monthlyRent", terms.monthlyRent(), "billingMethod", terms.billingMethod())
                        : Map.of("monthlyRent", terms.monthlyRent(), "baseDays", Proration.BASE_DAYS,
                                "derivedRate", derivedRate, "rateUsed", derivedRate, "days", days,
                                "formula", "monthlyRent / 30 * days");
                insertRecordIdempotently(cycle.hostelId(), cycle.residentId(), terms.id(), periodStart, periodEnd,
                        periodStart, amount, type, details);
                periodStart = periodEnd;
            }
        }
    }

    private RentTerms termsFor(UUID residentId, UUID hostelId, LocalDate effectiveDate) {
        return jdbc.query("""
                SELECT id, monthly_rent, daily_rate, billing_method, cycle_day
                FROM resident_rent_terms
                WHERE resident_id = ? AND hostel_id = ? AND effective_from <= ?
                  AND (effective_to IS NULL OR effective_to > ?)
                ORDER BY effective_from DESC
                LIMIT 1
                """, rs -> {
            if (!rs.next()) {
                throw new IllegalStateException("No rent terms found for resident " + residentId + " on " + effectiveDate);
            }
            return new RentTerms(rs.getObject("id", UUID.class), rs.getBigDecimal("monthly_rent"),
                    rs.getBigDecimal("daily_rate"), rs.getString("billing_method"), rs.getInt("cycle_day"));
        }, residentId, hostelId, effectiveDate, effectiveDate);
    }

    /**
     * A day-based stay: one charge, days x rate, dated the day he arrives.
     * Nothing else is ever raised for him - the scheduler skips DAILY residents.
     */
    public void createDailyStay(UUID hostelId, UUID residentId, UUID termsId, LocalDate from,
                                int days, BigDecimal dailyRate) {
        BigDecimal amount = dailyRate.multiply(BigDecimal.valueOf(days))
                .setScale(2, RoundingMode.HALF_UP);
        insertRecord(hostelId, residentId, termsId, from, from.plusDays(days), from, amount,
                "PRORATION", Map.of("billingMode", "DAILY", "days", days, "dailyRate", dailyRate,
                        "formula", "days * dailyRate"));
    }

    // ---- checkout settlement -------------------------------------------------

    /**
     * What the resident has been billed and what he has paid. Every balance
     * figure in the app is these two numbers - the difference, floored at zero
     * on whichever side is larger.
     */
    public record Balance(BigDecimal billed, BigDecimal paid) {
        public BigDecimal due() {
            return billed.subtract(paid).max(BigDecimal.ZERO);
        }

        public BigDecimal credit() {
            return paid.subtract(billed).max(BigDecimal.ZERO);
        }
    }

    public Balance balance(UUID hostelId, UUID residentId) {
        BigDecimal billed = jdbc.queryForObject(
                "SELECT COALESCE(sum(amount), 0) FROM rent_records WHERE resident_id = ? AND hostel_id = ?",
                BigDecimal.class, residentId, hostelId);
        BigDecimal paid = jdbc.queryForObject(
                "SELECT COALESCE(sum(amount), 0) FROM rent_payments WHERE resident_id = ? AND hostel_id = ?",
                BigDecimal.class, residentId, hostelId);
        return new Balance(billed, paid);
    }

    /**
     * Settle the rent when the resident leaves: cut the period he is in, drop the
     * charges that had not started, then close the account.
     *
     * <p>Rent already paid for days he will not stay is either refunded (a
     * negative payment) or kept (a charge, "unused rent retained"), so the
     * account ends at zero either way.
     *
     * @param refundUnusedRent true to give back part or all of the unused rent
     * @param refundAmount     how much to give back, null for all of it
     * @param refundMethod     CASH, UPI or BANK_TRANSFER
     */
    /**
     * @param chargeOverride what the owner decided to charge for the stay, or
     *                       null to charge the days stayed at the period's rate
     */
    /**
     * Checking out mid-period charges only the days the resident was actually
     * there. A monthly cycle that runs to the 1st becomes "the 1st to the day he
     * left"; a daily stay becomes the days he stayed, not the days he booked.
     * Whatever he already paid stays paid, so a shorter stay leaves a credit.
     *
     * @return what was settled, or settled=false when there was nothing to cut
     */
    @Transactional
    public Map<String, Object> settleAtCheckout(UUID hostelId, UUID residentId, LocalDate checkoutOn,
                                                Boolean refundUnusedRent, BigDecimal refundAmount,
                                                String refundMethod, UUID ownerId, BigDecimal chargeOverride) {
        // charges for periods that start on or after the day he left were never
        // earned: the next cycle raised at check-in, or the second half a split
        // created when the rent changed that same day
        jdbc.update("""
                DELETE FROM rent_records
                WHERE resident_id = ? AND hostel_id = ?
                  AND record_type IN ('CYCLE_RENT', 'PRORATION')
                  AND period_start >= ?
                """, residentId, hostelId, checkoutOn);

        String mode = jdbc.queryForObject("""
                SELECT billing_mode FROM resident_rent_terms
                WHERE resident_id = ? AND hostel_id = ? AND effective_to IS NULL
                ORDER BY effective_from DESC LIMIT 1
                """, String.class, residentId, hostelId);
        Map<String, Object> settled = "DAILY".equals(mode)
                ? settleDailyStay(hostelId, residentId, checkoutOn, chargeOverride)
                : settleMonthlyCycle(hostelId, residentId, checkoutOn, chargeOverride);

        BigDecimal totalRent = jdbc.queryForObject(
                "SELECT COALESCE(sum(amount), 0) FROM rent_records WHERE resident_id = ? AND hostel_id = ?",
                BigDecimal.class, residentId, hostelId);
        BigDecimal totalPaid = jdbc.queryForObject(
                "SELECT COALESCE(sum(amount), 0) FROM rent_payments WHERE resident_id = ? AND hostel_id = ?",
                BigDecimal.class, residentId, hostelId);
        BigDecimal credit = totalPaid.subtract(totalRent).max(BigDecimal.ZERO);

        BigDecimal refunded = BigDecimal.ZERO;
        if (credit.signum() > 0 && Boolean.TRUE.equals(refundUnusedRent)) {
            refunded = refundAmount == null ? credit : refundAmount.min(credit).max(BigDecimal.ZERO);
            refunded = refunded.setScale(2, RoundingMode.HALF_UP);
            if (refunded.signum() > 0) {
                String method = refundMethod == null || refundMethod.isBlank() ? "CASH" : refundMethod;
                jdbc.update("""
                        INSERT INTO rent_payments
                          (hostel_id, resident_id, amount, payment_date, method, note, recorded_by_owner_id)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """, hostelId, residentId, refunded.negate(), checkoutOn, method,
                        "Unused rent refunded at checkout", ownerId);
            }
        }

        // whatever of the unused rent is not given back is kept: charge it, so
        // the account closes at zero instead of carrying credit for ever
        BigDecimal retained = credit.subtract(refunded);
        if (retained.signum() > 0) {
            UUID termsId = jdbc.queryForObject("""
                    SELECT id FROM resident_rent_terms
                    WHERE resident_id = ? AND hostel_id = ? AND effective_to IS NULL
                    ORDER BY effective_from DESC LIMIT 1
                    """, UUID.class, residentId, hostelId);
            jdbc.update("""
                    INSERT INTO rent_records
                      (hostel_id, resident_id, rent_terms_id, period_start, period_end, due_date,
                       amount, record_type, calculation_details)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'ADJUSTMENT', ?::jsonb)
                    """, hostelId, residentId, termsId, checkoutOn, checkoutOn.plusDays(1), checkoutOn,
                    retained.setScale(2, RoundingMode.HALF_UP),
                    "{\"kind\": \"UNUSED_RENT_RETAINED\", \"unusedRent\": " + credit.toPlainString() + "}");
        }

        Map<String, Object> out = new java.util.LinkedHashMap<>(settled);
        out.put("unusedRent", credit);
        out.put("refundedUnusedRent", refunded);
        out.put("retainedUnusedRent", retained);
        return out;
    }

    private Map<String, Object> settleDailyStay(UUID hostelId, UUID residentId, LocalDate checkoutOn,
                                                BigDecimal chargeOverride) {
        // a daily stay can have been split by a rate change: settle only the
        // charge that covers the day he leaves, at its own rate
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.id AS record_id, r.period_start::text AS "from", r.period_end::text AS "to",
                       r.amount, t.daily_rate
                FROM rent_records r JOIN resident_rent_terms t ON t.id = r.rent_terms_id
                WHERE r.resident_id = ? AND r.hostel_id = ? AND r.record_type = 'PRORATION'
                  AND r.period_start < ?
                ORDER BY r.period_start DESC LIMIT 1
                """, residentId, hostelId, checkoutOn);
        if (rows.isEmpty()) return Map.of("settled", false);
        Map<String, Object> row = rows.get(0);
        LocalDate from = LocalDate.parse(String.valueOf(row.get("from")));
        long days = ChronoUnit.DAYS.between(from, checkoutOn);
        if (days <= 0) return Map.of("settled", false);
        BigDecimal rate = new BigDecimal(String.valueOf(row.get("daily_rate")));
        BigDecimal amount = rate.multiply(BigDecimal.valueOf(days)).setScale(2, RoundingMode.HALF_UP);
        if (chargeOverride != null) amount = chargeOverride.setScale(2, RoundingMode.HALF_UP);
        BigDecimal was = new BigDecimal(String.valueOf(row.get("amount")));
        if (amount.compareTo(was) == 0) return Map.of("settled", false);

        jdbc.update("""
                UPDATE rent_records
                SET amount = ?, period_end = ?, due_date = LEAST(due_date, ?),
                    calculation_details = calculation_details || ?::jsonb
                WHERE id = ?
                """, amount, checkoutOn, checkoutOn,
                "{\"settledAtCheckout\": true, \"daysStayed\": " + days
                        + ", \"wasCharged\": " + was.toPlainString() + "}",
                row.get("record_id"));
        return settlement("DAILY", days, was, amount);
    }

    private Map<String, Object> settleMonthlyCycle(UUID hostelId, UUID residentId, LocalDate checkoutOn,
                                                   BigDecimal chargeOverride) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.id, r.period_start::text AS "from", r.period_end::text AS "to",
                       r.amount, t.monthly_rent, t.cycle_day, r.record_type AS "type"
                FROM rent_records r JOIN resident_rent_terms t ON t.id = r.rent_terms_id
                WHERE r.resident_id = ? AND r.hostel_id = ?
                  AND r.record_type IN ('CYCLE_RENT', 'PRORATION')
                  AND r.period_start <= ? AND r.period_end > ?
                ORDER BY r.period_start DESC LIMIT 1
                """, residentId, hostelId, checkoutOn, checkoutOn);
        if (rows.isEmpty()) return Map.of("settled", false);
        Map<String, Object> row = rows.get(0);
        LocalDate from = LocalDate.parse(String.valueOf(row.get("from")));
        long days = ChronoUnit.DAYS.between(from, checkoutOn);
        if (days <= 0) return Map.of("settled", false);
        BigDecimal monthly = new BigDecimal(String.valueOf(row.get("monthly_rent")));
        BigDecimal was = new BigDecimal(String.valueOf(row.get("amount")));
        BigDecimal amount;
        long periodDays = ChronoUnit.DAYS.between(from, LocalDate.parse(String.valueOf(row.get("to"))));
        if ("PRORATION".equals(String.valueOf(row.get("type"))) && periodDays > 0) {
            BigDecimal perDay = was.divide(BigDecimal.valueOf(periodDays), 4, RoundingMode.HALF_UP);
            amount = perDay.multiply(BigDecimal.valueOf(days)).setScale(2, RoundingMode.HALF_UP);
        } else {
            // a full cycle is a whole month: the days he stayed are days / the
            // days of that month of its rent - the same rule a split uses
            int cycleDay = row.get("cycle_day") == null ? 0 : ((Number) row.get("cycle_day")).intValue();
            long monthDays = Proration.BASE_DAYS;
            amount = monthDays > 0
                    ? monthly.multiply(BigDecimal.valueOf(days))
                            .divide(BigDecimal.valueOf(monthDays), 2, RoundingMode.HALF_UP)
                    : Proration.amount(monthly, null, days);
        }
        if (chargeOverride != null) amount = chargeOverride.setScale(2, RoundingMode.HALF_UP);
        if (amount.compareTo(was) == 0) return Map.of("settled", false);

        jdbc.update("""
                UPDATE rent_records
                SET amount = ?, period_end = ?, due_date = LEAST(due_date, ?),
                    calculation_details = calculation_details || ?::jsonb
                WHERE id = ?
                """, amount, checkoutOn, checkoutOn,
                "{\"settledAtCheckout\": true, \"daysStayed\": " + days
                        + ", \"wasCharged\": " + was.toPlainString() + "}",
                row.get("id"));
        return settlement("MONTHLY", days, was, amount);
    }

    private String mode(String value) {
        return value;
    }

    private Map<String, Object> settlement(String mode, long days, BigDecimal was, BigDecimal now) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("settled", true);
        out.put("billingMode", mode);
        out.put("daysStayed", days);
        out.put("wasCharged", was);
        out.put("nowCharged", now);
        out.put("difference", was.subtract(now));
        return out;
    }

    // ---- splitting the current cycle on a room move -------------------------

    /**
     * A resident who moves rooms mid-cycle on a different rent pays the old rent
     * for the days before the move and the new one after. The cycle record that
     * is already billed is cut at the move date and the second half is raised at
     * the new rent.
     */
    @Transactional
    public Map<String, Object> splitCycleAtMove(UUID hostelId, UUID residentId, LocalDate moveOn,
                                                BigDecimal newMonthlyRent, UUID newTermsId) {
        return splitCycleAtMove(hostelId, residentId, moveOn, newMonthlyRent, newTermsId, null, null);
    }

    public Map<String, Object> splitCycleAtMove(UUID hostelId, UUID residentId, LocalDate moveOn,
                                                BigDecimal newMonthlyRent, UUID newTermsId,
                                                BigDecimal newDailyRate) {
        return splitCycleAtMove(hostelId, residentId, moveOn, newMonthlyRent, newTermsId, newDailyRate, null);
    }

    /**
     * @param newDailyRate the per-day rate for the days from the move on, or null for monthly / 30
     * @param oldDailyRate the per-day rate the owner set for the days before, or null to keep
     *                     whatever the period was billed at
     */
    public Map<String, Object> splitCycleAtMove(UUID hostelId, UUID residentId, LocalDate moveOn,
                                                BigDecimal newMonthlyRent, UUID newTermsId,
                                                BigDecimal newDailyRate, BigDecimal oldDailyRate) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.id, r.period_start::text AS "from", r.period_end::text AS "to",
                       r.due_date::text AS due, r.amount, t.monthly_rent, r.rent_terms_id,
                       t.cycle_day AS cycle_day, r.record_type AS "type"
                FROM rent_records r JOIN resident_rent_terms t ON t.id = r.rent_terms_id
                WHERE r.resident_id = ? AND r.hostel_id = ?
                  AND r.record_type IN ('CYCLE_RENT', 'PRORATION')
                  AND r.period_start <= ? AND r.period_end > ?
                ORDER BY r.period_start DESC LIMIT 1
                """, residentId, hostelId, moveOn, moveOn);
        if (rows.isEmpty()) return Map.of("split", false);

        Map<String, Object> row = rows.get(0);
        LocalDate from = LocalDate.parse(String.valueOf(row.get("from")));
        LocalDate to = LocalDate.parse(String.valueOf(row.get("to")));
        LocalDate due = LocalDate.parse(String.valueOf(row.get("due")));
        BigDecimal oldMonthly = new BigDecimal(String.valueOf(row.get("monthly_rent")));
        long totalDays = ChronoUnit.DAYS.between(from, to);
        long oldDays = ChronoUnit.DAYS.between(from, moveOn);
        long newDays = totalDays - oldDays;
        BigDecimal was = new BigDecimal(String.valueOf(row.get("amount")));

        String recordType = row.get("type") == null ? "CYCLE_RENT" : String.valueOf(row.get("type"));
        long monthDaysForRate = Proration.BASE_DAYS;
        BigDecimal newRateForCycle = newDailyRate != null ? newDailyRate
                : (newMonthlyRent == null ? null
                        : (monthDaysForRate > 0 ? newMonthlyRent.divide(BigDecimal.valueOf(monthDaysForRate), 4, RoundingMode.HALF_UP)
                                                : Proration.derivedRate(newMonthlyRent)));
        // the billed amount is the real "before": by now the terms row may
        // already carry the new rent, since it was re-dated a moment ago
        BigDecimal billedMonthly = "PRORATION".equals(recordType) ? oldMonthly : was;
        BigDecimal oldRateForCycle = oldDailyRate != null ? oldDailyRate
                : (monthDaysForRate > 0 && billedMonthly != null
                        ? was.divide(BigDecimal.valueOf(monthDaysForRate), 4, RoundingMode.HALF_UP)
                        : null);

        // the rent did not actually change - leave the bill alone
        if (newRateForCycle != null && oldRateForCycle != null
                && newRateForCycle.compareTo(oldRateForCycle) == 0) {
            return Map.of("split", false);
        }

        if (oldDays <= 0) {
            // the cycle started today - the whole period is at the new rent. A
            // full cycle costs the monthly rent, not monthly/30 x its day count
            // a record that starts on the cycle day is a whole month and costs
            // the monthly rent; a second half left by an earlier split is a part
            // of a month and is still days x rate
            int cycleDay = row.get("cycle_day") == null ? 0 : ((Number) row.get("cycle_day")).intValue();
            boolean fullCycle = "CYCLE_RENT".equals(recordType) && cycleDay > 0
                    && from.getDayOfMonth() == Math.min(cycleDay, from.lengthOfMonth());
            BigDecimal amount;
            if (newDailyRate != null) {
                amount = newDailyRate.multiply(BigDecimal.valueOf(totalDays)).setScale(2, RoundingMode.HALF_UP);
            } else if (fullCycle && newMonthlyRent != null) {
                amount = newMonthlyRent.setScale(2, RoundingMode.HALF_UP);
            } else if ("CYCLE_RENT".equals(recordType) && newMonthlyRent != null && monthDaysForRate > 0) {
                // a second half left by an earlier split: part of the same month
                amount = newMonthlyRent.multiply(BigDecimal.valueOf(totalDays))
                        .divide(BigDecimal.valueOf(monthDaysForRate), 2, RoundingMode.HALF_UP);
            } else {
                amount = Proration.amount(newMonthlyRent, null, totalDays);
            }
            jdbc.update("UPDATE rent_records SET amount = ?, rent_terms_id = ?, calculation_details = calculation_details || ?::jsonb WHERE id = ?",
                    amount, newTermsId,
                    "{\"reratedOnMove\": true, \"wasCharged\": " + was.toPlainString() + "}", row.get("id"));
            return splitResult(BigDecimal.ZERO, oldDays, newDays, was, amount);
        }

        // a full cycle is a whole month: its rent is split over the days that
        // month actually has (31 in December, 28 in February), so the two halves
        // always add back to the month's rent. A prorated first bill is part of
        // a month and keeps the per-day rate it was raised at.
        boolean fullMonth = "CYCLE_RENT".equals(recordType) && monthDaysForRate > 0;
        BigDecimal oldAmount;
        if (oldDailyRate != null && oldDailyRate.signum() > 0) {
            oldAmount = oldDailyRate.multiply(BigDecimal.valueOf(oldDays)).setScale(2, RoundingMode.HALF_UP);
        } else if (fullMonth) {
            oldAmount = billedMonthly.multiply(BigDecimal.valueOf(oldDays))
                    .divide(BigDecimal.valueOf(monthDaysForRate), 2, RoundingMode.HALF_UP);
        } else {
            BigDecimal perDay = totalDays > 0
                    ? was.divide(BigDecimal.valueOf(totalDays), 4, RoundingMode.HALF_UP)
                    : Proration.derivedRate(billedMonthly);
            oldAmount = perDay.multiply(BigDecimal.valueOf(oldDays)).setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal newAmount;
        if (newDailyRate != null) {
            newAmount = newDailyRate.multiply(BigDecimal.valueOf(newDays)).setScale(2, RoundingMode.HALF_UP);
        } else if (fullMonth) {
            newAmount = newMonthlyRent.multiply(BigDecimal.valueOf(newDays))
                    .divide(BigDecimal.valueOf(monthDaysForRate), 2, RoundingMode.HALF_UP);
        } else {
            newAmount = Proration.amount(newMonthlyRent, null, newDays);
        }
        jdbc.update("""
                UPDATE rent_records
                SET amount = ?, period_end = ?, calculation_details = calculation_details || ?::jsonb
                WHERE id = ?
                """, oldAmount, moveOn,
                "{\"splitOnMove\": true, \"days\": " + oldDays + ", \"wasCharged\": " + was.toPlainString() + "}",
                row.get("id"));
        insertRecord(hostelId, residentId, newTermsId, moveOn, to, moveOn, newAmount, recordType,
                Map.of("splitOnMove", true, "days", newDays, "monthlyRent", newMonthlyRent,
                        "formula", "monthlyRent / 30 * days"));
        return splitResult(oldAmount, oldDays, newDays, was, newAmount);
    }


    private Map<String, Object> splitResult(BigDecimal oldAmount, long oldDays, long newDays,
                                            BigDecimal was, BigDecimal newAmount) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("split", true);
        out.put("oldDays", oldDays);
        out.put("newDays", newDays);
        out.put("oldPart", oldAmount);
        out.put("newPart", newAmount);
        out.put("wasCharged", was);
        return out;
    }

    private void insertRecord(UUID hostelId, UUID residentId, UUID termsId,
                              LocalDate periodStart, LocalDate periodEnd, LocalDate dueDate,
                              BigDecimal amount, String recordType, Map<String, Object> details) {
        insert(hostelId, residentId, termsId, periodStart, periodEnd, dueDate, amount, recordType, details, false);
    }

    private void insertRecordIdempotently(UUID hostelId, UUID residentId, UUID termsId,
                                          LocalDate periodStart, LocalDate periodEnd, LocalDate dueDate,
                                          BigDecimal amount, String recordType, Map<String, Object> details) {
        insert(hostelId, residentId, termsId, periodStart, periodEnd, dueDate, amount, recordType, details, true);
    }

    private void insert(UUID hostelId, UUID residentId, UUID termsId,
                        LocalDate periodStart, LocalDate periodEnd, LocalDate dueDate,
                        BigDecimal amount, String recordType, Map<String, Object> details, boolean ignoreDuplicate) {
        try {
            String json = objectMapper.writeValueAsString(details);
            String conflict = ignoreDuplicate
                    ? "ON CONFLICT (resident_id, period_start, period_end, record_type) DO NOTHING"
                    : "";
            jdbc.update("""
                    INSERT INTO rent_records
                      (hostel_id, resident_id, rent_terms_id, period_start, period_end, due_date, amount, record_type, calculation_details)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                    """ + conflict, hostelId, residentId, termsId, periodStart, periodEnd, dueDate, amount, recordType, json);
        } catch (Exception exception) {
            throw new IllegalStateException("Could not create rent record", exception);
        }
    }

    private LocalDate cycleBoundaryOnOrAfter(LocalDate date, int cycleDay) {
        LocalDate thisMonth = cycleDate(YearMonth.from(date), cycleDay);
        return thisMonth.isBefore(date) ? cycleDate(YearMonth.from(date).plusMonths(1), cycleDay) : thisMonth;
    }

    private LocalDate nextCycleBoundary(LocalDate cycleStart, int cycleDay) {
        LocalDate thisMonth = cycleDate(YearMonth.from(cycleStart), cycleDay);
        YearMonth target = thisMonth.isAfter(cycleStart)
                ? YearMonth.from(cycleStart)
                : YearMonth.from(cycleStart).plusMonths(1);
        return cycleDate(target, cycleDay);
    }

    private LocalDate cycleDate(YearMonth month, int cycleDay) {
        return month.atDay(Math.min(cycleDay, month.lengthOfMonth()));
    }

    private record ResidentCycle(UUID residentId, UUID hostelId, LocalDate nextPeriodStart) {
    }

    private record RentTerms(UUID id, BigDecimal monthlyRent, BigDecimal dailyRate,
                             String billingMethod, int cycleDay) {
    }
}