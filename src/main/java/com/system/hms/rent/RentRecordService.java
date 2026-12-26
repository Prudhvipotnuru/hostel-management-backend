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