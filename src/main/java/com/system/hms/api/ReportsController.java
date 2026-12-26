package com.system.hms.api;

import com.system.hms.support.HostelAccess;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.core.Authentication;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The numbers an owner actually asks for: what came in, what was billed, who
 * still owes and how old that is, how full the hostel is, and how much of other
 * people's money is being held.
 *
 * <p>Read-only. Nothing here changes a record.
 */
@RestController
@RequestMapping("/api/v1")
public class ReportsController extends ApiSupport {

    private final JdbcTemplate jdbc;

    public ReportsController(JdbcTemplate jdbc, HostelAccess hostelAccess) {
        super(hostelAccess);
        this.jdbc = jdbc;
    }

    @GetMapping("/reports/overview")
    public Map<String, Object> overview(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        YearMonth thisMonth = YearMonth.from(today);
        LocalDate monthStart = thisMonth.atDay(1);
        LocalDate monthEnd = thisMonth.atEndOfMonth();

        Map<String, Object> out = new LinkedHashMap<>();

        out.put("month", thisMonth.toString());
        out.put("collectedThisMonth", jdbc.queryForObject("""
                SELECT COALESCE(sum(amount), 0) FROM rent_payments
                WHERE hostel_id = ? AND payment_date BETWEEN ? AND ?
                """, BigDecimal.class, hostelId, monthStart, monthEnd));
        out.put("billedThisMonth", jdbc.queryForObject("""
                SELECT COALESCE(sum(amount), 0) FROM rent_records
                WHERE hostel_id = ? AND due_date BETWEEN ? AND ?
                """, BigDecimal.class, hostelId, monthStart, monthEnd));

        // what residents owe, summed per resident and floored at zero - a
        // resident who overpaid is in credit, not someone else's debt, so the
        // headline matches the aging buckets below it
        out.put("outstanding", jdbc.queryForObject("""
                SELECT COALESCE(sum(GREATEST(0, bal)), 0) FROM (
                    SELECT COALESCE(SUM(r.amount), 0)
                         - COALESCE((SELECT SUM(p.amount) FROM rent_payments p
                                     WHERE p.resident_id = r.resident_id AND p.hostel_id = r.hostel_id), 0) AS bal
                    FROM rent_records r WHERE r.hostel_id = ?
                    GROUP BY r.resident_id, r.hostel_id
                ) per_resident
                """, BigDecimal.class, hostelId));

        out.put("occupancy", occupancy(hostelId));
        out.put("depositsHeld", jdbc.queryForObject("""
                SELECT COALESCE(sum(CASE transaction_type
                        WHEN 'COLLECTION' THEN amount ELSE -amount END), 0)
                FROM security_deposit_transactions WHERE hostel_id = ?
                """, BigDecimal.class, hostelId));
        out.put("monthly", monthlySeries(hostelId, thisMonth));
        out.put("aging", aging(hostelId, today));
        return out;
    }

    private Map<String, Object> occupancy(UUID hostelId) {
        Map<String, Object> beds = jdbc.queryForMap("""
                SELECT count(*) AS total,
                       count(*) FILTER (WHERE EXISTS (
                           SELECT 1 FROM bed_allocations a WHERE a.bed_id = b.id AND a.ended_on IS NULL)) AS occupied
                FROM beds b JOIN rooms ro ON ro.id = b.room_id
                WHERE b.hostel_id = ? AND b.status <> 'INACTIVE' AND ro.archived_at IS NULL
                """, hostelId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", ((Number) beds.get("total")).intValue());
        out.put("occupied", ((Number) beds.get("occupied")).intValue());
        return out;
    }

    /** Billed and collected for the last six months, oldest first. */
    private List<Map<String, Object>> monthlySeries(UUID hostelId, YearMonth thisMonth) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int back = 5; back >= 0; back--) {
            YearMonth month = thisMonth.minusMonths(back);
            LocalDate from = month.atDay(1);
            LocalDate to = month.atEndOfMonth();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month", month.toString());
            row.put("billed", jdbc.queryForObject("""
                    SELECT COALESCE(sum(amount), 0) FROM rent_records
                    WHERE hostel_id = ? AND due_date BETWEEN ? AND ?
                    """, BigDecimal.class, hostelId, from, to));
            row.put("collected", jdbc.queryForObject("""
                    SELECT COALESCE(sum(amount), 0) FROM rent_payments
                    WHERE hostel_id = ? AND payment_date BETWEEN ? AND ?
                    """, BigDecimal.class, hostelId, from, to));
            out.add(row);
        }
        return out;
    }

    /**
     * What is still owed, by how long it has been owed. Payments are applied
     * oldest-due first, the same way the balance screen reads them.
     */
    private List<Map<String, Object>> aging(UUID hostelId, LocalDate today) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                WITH ordered AS (
                    SELECT r.resident_id, r.due_date, r.amount,
                           SUM(r.amount) OVER (PARTITION BY r.resident_id
                                               ORDER BY r.due_date, r.period_start, r.id) AS cum
                    FROM rent_records r WHERE r.hostel_id = ?
                ),
                paid AS (
                    SELECT resident_id, COALESCE(SUM(amount), 0) AS paid
                    FROM rent_payments WHERE hostel_id = ? GROUP BY resident_id
                )
                SELECT o.due_date::text AS due,
                       GREATEST(0, LEAST(o.amount, o.cum - COALESCE(p.paid, 0))) AS outstanding
                FROM ordered o LEFT JOIN paid p ON p.resident_id = o.resident_id
                WHERE GREATEST(0, LEAST(o.amount, o.cum - COALESCE(p.paid, 0))) > 0
                """, hostelId, hostelId);

        long[] buckets = new long[4];
        BigDecimal[] amounts = {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        for (Map<String, Object> row : rows) {
            LocalDate due = LocalDate.parse(String.valueOf(row.get("due")));
            long age = ChronoUnit.DAYS.between(due, today);
            int bucket = age <= 0 ? 0 : age <= 7 ? 0 : age <= 30 ? 1 : age <= 60 ? 2 : 3;
            buckets[bucket]++;
            amounts[bucket] = amounts[bucket].add(new BigDecimal(String.valueOf(row.get("outstanding"))));
        }
        String[] labels = {"Up to 7 days", "8 to 30 days", "31 to 60 days", "Over 60 days"};
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("label", labels[i]);
            row.put("count", buckets[i]);
            row.put("amount", amounts[i]);
            out.add(row);
        }
        return out;
    }
}
