package com.system.hms.api;

import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.system.hms.support.FeatureKeys;
import com.system.hms.support.HostelAccess;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.system.hms.api.dto.*;

/** Hostels and the dashboard summary. */
@RestController
@RequestMapping("/api/v1")
public class HostelController extends ApiSupport {
    private static final Logger log = LoggerFactory.getLogger(HostelController.class);
    private final JdbcTemplate jdbc;

    public HostelController(JdbcTemplate jdbc, HostelAccess hostelAccess) {
        super(hostelAccess);
        this.jdbc = jdbc;
    }

    @GetMapping("/hostels")
    public List<Map<String, Object>> listHostels(Authentication auth) {
        List<Map<String, Object>> hostels = jdbc.queryForList("""
                SELECT id, name, address, currency, time_zone AS "timeZone",
                       default_monthly_rent AS "defaultMonthlyRent",
                       default_daily_rate AS "defaultDailyRate"
                FROM hostels WHERE owner_id = ? ORDER BY name
                """, ownerId(auth));
        for (Map<String, Object> hostel : hostels) {
            List<String> stored = jdbc.queryForList(
                    "SELECT feature_key FROM hostel_features WHERE hostel_id = ? ORDER BY feature_key",
                    String.class, hostel.get("id"));
            hostel.put("features", FeatureKeys.resolve(stored,
                    message -> log.warn("{}", message)));
        }
        return hostels;
    }

    //API to create a new hostel

    @PostMapping("/hostels")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createHostel(Authentication auth, @Valid @RequestBody CreateHostelRequest request) {
        return jdbc.queryForMap("""
                INSERT INTO hostels (owner_id, name, address, currency, time_zone, default_monthly_rent, default_daily_rate)
                VALUES (?, ?, ?, 'INR', 'Asia/Kolkata', ?, ?)
                RETURNING id, name, address, currency, time_zone AS "timeZone",
                          default_monthly_rent AS "defaultMonthlyRent", default_daily_rate AS "defaultDailyRate"
                """, ownerId(auth), request.name().trim(), request.address(),
                request.defaultMonthlyRent(), request.defaultDailyRate());
    }

    @GetMapping("/dashboard")
    public Map<String, Object> dashboard(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        LocalDate monthStart = YearMonth.from(today).atDay(1);
        LocalDate nextMonth = monthStart.plusMonths(1);
        Integer residents = jdbc.queryForObject(
                "SELECT count(*) FROM residents WHERE hostel_id = ? AND status = 'ACTIVE'", Integer.class, hostelId);
        Integer occupied = jdbc.queryForObject(
                "SELECT count(*) FROM bed_allocations WHERE hostel_id = ? AND ended_on IS NULL", Integer.class, hostelId);
        Integer beds = jdbc.queryForObject(
                "SELECT count(*) FROM beds WHERE hostel_id = ? AND status <> 'INACTIVE'", Integer.class, hostelId);
        Integer availableBeds = jdbc.queryForObject("""
                SELECT count(*) FROM beds b
                WHERE b.hostel_id = ? AND b.status = 'AVAILABLE'
                  AND NOT EXISTS (SELECT 1 FROM bed_allocations a WHERE a.bed_id = b.id AND a.ended_on IS NULL)
                """, Integer.class, hostelId);
        BigDecimal collection = jdbc.queryForObject("""
                SELECT COALESCE(sum(amount), 0) FROM rent_payments
                WHERE hostel_id = ? AND payment_date >= ? AND payment_date < ?
                """, BigDecimal.class, hostelId, monthStart, nextMonth);
        BigDecimal dues = jdbc.queryForObject("""
                WITH charges AS (
                    SELECT resident_id, hostel_id, sum(amount) AS total
                    FROM rent_records WHERE due_date <= ? GROUP BY resident_id, hostel_id
                ),
                payments AS (
                    SELECT resident_id, hostel_id, sum(amount) AS total
                    FROM rent_payments WHERE payment_date <= ? GROUP BY resident_id, hostel_id
                )
                SELECT COALESCE(sum(GREATEST(COALESCE(c.total, 0) - COALESCE(p.total, 0), 0)), 0)
                FROM charges c
                LEFT JOIN payments p ON p.resident_id = c.resident_id AND p.hostel_id = c.hostel_id
                WHERE c.hostel_id = ?
                """, BigDecimal.class, today, today, hostelId);
        BigDecimal rentCredit = jdbc.queryForObject("""
                SELECT COALESCE(sum(GREATEST(COALESCE(p.total, 0) - COALESCE(c.total, 0), 0)), 0)
                FROM residents r
                LEFT JOIN (
                    SELECT resident_id, hostel_id, sum(amount) AS total
                    FROM rent_records WHERE hostel_id = ? GROUP BY resident_id, hostel_id
                ) c ON c.resident_id = r.id AND c.hostel_id = r.hostel_id
                LEFT JOIN (
                    SELECT resident_id, hostel_id, sum(amount) AS total
                    FROM rent_payments WHERE hostel_id = ? GROUP BY resident_id, hostel_id
                ) p ON p.resident_id = r.id AND p.hostel_id = r.hostel_id
                WHERE r.hostel_id = ?
                """, BigDecimal.class, hostelId, hostelId, hostelId);
        return Map.ofEntries(
                Map.entry("totalResidents", residents), Map.entry("occupiedBeds", occupied),
                Map.entry("availableBeds", availableBeds), Map.entry("totalBeds", beds),
                Map.entry("occupancyPercent", beds == 0 ? 0 : Math.round(occupied * 100.0 / beds)),
                Map.entry("rentCollectedThisMonth", collection), Map.entry("rentDues", dues),
                Map.entry("rentCredit", rentCredit), Map.entry("currency", "INR"),
                Map.entry("periodStart", monthStart), Map.entry("periodEnd", nextMonth));
    }
}
