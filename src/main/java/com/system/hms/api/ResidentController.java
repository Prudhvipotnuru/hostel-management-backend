package com.system.hms.api;

import com.system.hms.rent.RentRecordService;
import com.system.hms.rent.RentSql;

import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import com.system.hms.support.HostelAccess;
import com.system.hms.support.Values;

import jakarta.validation.Valid;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.system.hms.api.dto.*;

/** Residents: listing, check-in, profile, bed moves and checkout. */
@RestController
@RequestMapping("/api/v1")
public class ResidentController extends ApiSupport {
    private final JdbcTemplate jdbc;
    private final RentRecordService rentRecordService;
    private final com.system.hms.rent.RentTermsWriter rentTermsWriter;
    private final org.springframework.transaction.support.TransactionTemplate tx;

    public ResidentController(JdbcTemplate jdbc, RentRecordService rentRecordService, HostelAccess hostelAccess,
                              com.system.hms.rent.RentTermsWriter rentTermsWriter,
                              org.springframework.transaction.PlatformTransactionManager transactions) {
        super(hostelAccess);
        this.jdbc = jdbc;
        this.rentRecordService = rentRecordService;
        this.rentTermsWriter = rentTermsWriter;
        this.tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
    }

    @GetMapping("/residents")
    public Map<String, Object> listResidents(Authentication auth,
                                             @RequestHeader("X-Hostel-Id") String hostelHeader,
                                             @RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = "20") int size,
                                             @RequestParam(required = false) String status,
                                             @RequestParam(required = false) String search) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        int limit = clampSize(size);
        String statusFilter = status == null || status.isBlank() || "all".equalsIgnoreCase(status)
                ? "all" : status.trim().toUpperCase();
        String q = search == null ? "" : search.trim();
        String like = "%" + q + "%";

        Long total = jdbc.queryForObject("""
                SELECT count(*) FROM residents r
                LEFT JOIN bed_allocations a ON a.resident_id = r.id AND a.ended_on IS NULL
                LEFT JOIN beds b ON b.id = a.bed_id
                LEFT JOIN rooms ro ON ro.id = b.room_id
                WHERE r.hostel_id = ?
                  AND (? = 'all' OR r.status = ?)
                  AND (? = '' OR r.full_name ILIKE ? OR r.phone_number ILIKE ?
                       OR COALESCE(ro.room_number, '') ILIKE ?)
                """, Long.class, hostelId, statusFilter, statusFilter, q, like, like, like);

        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.id, r.full_name AS "fullName", r.phone_number AS "phoneNumber",
                       r.email, r.status, r.joined_on AS "joinedOn",
                       b.bed_label AS "bedLabel", ro.room_number AS "roomNumber",
                       ro.note AS "roomNote",
                       t.monthly_rent AS "monthlyRent", t.daily_rate AS "dailyRate",
                       t.billing_mode AS "billingMode",
                       t.billing_method AS "billingMethod", t.cycle_day AS "cycleDay",
                       GREATEST(COALESCE(ch.total, 0) - COALESCE(pm.total, 0), 0) AS "amountDue",
                       GREATEST(COALESCE(pm.total, 0) - COALESCE(ch.total, 0), 0) AS "rentCredit"
                FROM residents r
                LEFT JOIN bed_allocations a ON a.resident_id = r.id AND a.ended_on IS NULL
                LEFT JOIN beds b ON b.id = a.bed_id
                LEFT JOIN rooms ro ON ro.id = b.room_id
                LEFT JOIN LATERAL (
                    SELECT monthly_rent, daily_rate, billing_method, cycle_day, billing_mode
                    FROM resident_rent_terms t
                    WHERE t.resident_id = r.id AND t.effective_to IS NULL
                    ORDER BY effective_from DESC LIMIT 1
                ) t ON true
                LEFT JOIN (
                    SELECT resident_id, hostel_id, sum(amount) AS total
                    FROM rent_records WHERE hostel_id = ? GROUP BY resident_id, hostel_id
                ) ch ON ch.resident_id = r.id AND ch.hostel_id = r.hostel_id
                LEFT JOIN (
                    SELECT resident_id, hostel_id, sum(amount) AS total
                    FROM rent_payments WHERE hostel_id = ? GROUP BY resident_id, hostel_id
                ) pm ON pm.resident_id = r.id AND pm.hostel_id = r.hostel_id
                WHERE r.hostel_id = ?
                  AND (? = 'all' OR r.status = ?)
                  AND (? = '' OR r.full_name ILIKE ? OR r.phone_number ILIKE ?
                       OR COALESCE(ro.room_number, '') ILIKE ?)
                ORDER BY r.status, r.full_name
                LIMIT ? OFFSET ?
                """, hostelId, hostelId, hostelId, statusFilter, statusFilter, q, like, like, like,
                limit, pageOffset(page, limit));

        Map<String, Object> body = pageOf(rows, total == null ? 0 : total, page, limit);
        // the counts behind the All / Active / Checked out tabs
        Map<String, Object> counts = new java.util.LinkedHashMap<>();
        jdbc.query("SELECT status, count(*) AS n FROM residents WHERE hostel_id = ? GROUP BY status",
                rs -> { counts.put(rs.getString("status"), rs.getLong("n")); }, hostelId);
        long all = 0;
        for (Object value : counts.values()) all += ((Number) value).longValue();
        counts.put("ALL", all);
        body.put("statusCounts", counts);
        return body;
    }

    @PostMapping("/residents")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> checkIn(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                       @Valid @RequestBody CheckInRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        Map<String, Object> defaults = jdbc.queryForMap(
                "SELECT default_monthly_rent, default_daily_rate FROM hostels WHERE id = ?", hostelId);
        BigDecimal monthlyRent = request.monthlyRent() == null
                ? (BigDecimal) defaults.get("default_monthly_rent") : request.monthlyRent();
        // the per-day figure for a monthly resident is derived: monthly / 30.
        // An explicit dailyRate is the owner's override for this bill.
        BigDecimal dailyRate = request.dailyRate() != null
                ? request.dailyRate()
                : com.system.hms.rent.Proration.derivedRate(monthlyRent);
        if (monthlyRent == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Set hostel default rent values or provide resident rent values");
        }

        String billingMode = request.billingMode() == null ? "MONTHLY" : request.billingMode().trim().toUpperCase();
        if (!java.util.Set.of("MONTHLY", "DAILY").contains(billingMode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "billingMode must be MONTHLY or DAILY");
        }
        if ("DAILY".equals(billingMode) && request.dailyRate() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A daily stay needs a daily rate");
        }
        String method = request.billingMethod() == null ? "JOINING_DATE" : request.billingMethod().trim().toUpperCase();
        int cycleDay = switch (method) {
            case "JOINING_DATE" -> request.joinedOn().getDayOfMonth();
            case "FIRST_OF_MONTH" -> 1;
            case "CUSTOM_DAY" -> {
                if (request.cycleDay() == null || request.cycleDay() < 1 || request.cycleDay() > 31) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Custom billing requires a day from 1 to 31");
                }
                yield request.cycleDay();
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported billing method");
        };

        LocalDate billingStart = request.billingStartOn() == null
                ? request.joinedOn() : request.billingStartOn();
        if (billingStart.isBefore(request.joinedOn())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Billing cannot start before the resident joined");
        }

        String phone = request.phoneNumber().replaceAll("[\\s()-]", "");
        UUID residentId = jdbc.queryForObject("""
                INSERT INTO residents (hostel_id, full_name, phone_number, email, joined_on, billing_start_on)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, request.fullName().trim(), phone, request.email(),
                request.joinedOn(), billingStart);
        UUID termsId = jdbc.queryForObject("""
                INSERT INTO resident_rent_terms
                  (hostel_id, resident_id, monthly_rent, daily_rate, billing_method, cycle_day, effective_from, billing_mode)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, residentId, monthlyRent, dailyRate, method, cycleDay, billingStart,
                billingMode);

        if (request.bedId() != null) {
            jdbc.queryForList("SELECT id FROM beds WHERE id = ? AND hostel_id = ? FOR UPDATE",
                    request.bedId(), hostelId);
            Integer available = jdbc.queryForObject("""
                    SELECT count(*) FROM beds b
                    WHERE b.id = ? AND b.hostel_id = ? AND b.status = 'AVAILABLE'
                      AND NOT EXISTS (SELECT 1 FROM bed_allocations a WHERE a.bed_id = b.id AND a.ended_on IS NULL)
                    """, Integer.class, request.bedId(), hostelId);
            if (available == null || available == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "That bed is unavailable");
            }
            jdbc.update("""
                    INSERT INTO bed_allocations (hostel_id, resident_id, bed_id, started_on)
                    VALUES (?, ?, ?, ?)
                    """, hostelId, residentId, request.bedId(), request.joinedOn());
        }

        if ("DAILY".equals(billingMode)) {
            // a day-based stay is one charge: days x rate. No cycles, no proration.
            if (request.stayDays() == null || request.stayDays() < 1) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "A daily stay needs the number of days");
            }
            rentRecordService.createDailyStay(hostelId, residentId, termsId, billingStart,
                    request.stayDays(), dailyRate);
        } else {
            rentRecordService.createInitialRecords(hostelId, residentId, termsId, billingStart,
                    method, cycleDay, monthlyRent, dailyRate, request.openingBalance(),
                    request.prorationAmount());
        }
        return jdbc.queryForMap("""
                SELECT id, full_name AS "fullName", phone_number AS "phoneNumber", status,
                       joined_on AS "joinedOn"
                FROM residents WHERE id = ?
                """, residentId);
    }

    // ---- resident detail ----------------------------------------------------

    @GetMapping("/residents/{residentId}")
    public ResidentDetail residentDetail(Authentication auth,
                                         @RequestHeader("X-Hostel-Id") String hostelHeader,
                                         @PathVariable UUID residentId) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, residentId, false);

        ResidentDetail base = jdbc.queryForObject("""
                SELECT r.id, r.full_name AS "fullName", r.phone_number AS "phoneNumber", r.email,
                       r.status, r.joined_on AS "joinedOn", r.checked_out_on AS "checkedOutOn",
                       b.id AS "bedId", b.bed_label AS "bedLabel", ro.room_number AS "roomNumber",
                       ro.note AS "roomNote",
                       t.monthly_rent AS "monthlyRent", t.daily_rate AS "dailyRate",
                       t.billing_mode AS "billingMode",
                       t.billing_method AS "billingMethod", t.cycle_day AS "cycleDay"
                FROM residents r
                LEFT JOIN bed_allocations a ON a.resident_id = r.id AND a.ended_on IS NULL
                LEFT JOIN beds b ON b.id = a.bed_id
                LEFT JOIN rooms ro ON ro.id = b.room_id
                LEFT JOIN LATERAL (
                    SELECT monthly_rent, daily_rate, billing_method, cycle_day, billing_mode
                    FROM resident_rent_terms tt
                    WHERE tt.resident_id = r.id AND tt.effective_to IS NULL
                    ORDER BY tt.effective_from DESC LIMIT 1
                ) t ON true
                WHERE r.id = ? AND r.hostel_id = ?
                """, (rs, rowNum) -> new ResidentDetail(
                        rs.getObject("id", UUID.class),
                        rs.getString("fullName"),
                        rs.getString("phoneNumber"),
                        rs.getString("email"),
                        rs.getString("status"),
                        rs.getObject("joinedOn", LocalDate.class),
                        rs.getObject("checkedOutOn", LocalDate.class),
                        rs.getObject("bedId", UUID.class),
                        rs.getString("bedLabel"),
                        rs.getString("roomNumber"),
                        rs.getString("roomNote"),
                        rs.getBigDecimal("monthlyRent"),
                        rs.getBigDecimal("dailyRate"),
                        rs.getString("billingMode"),
                        rs.getString("billingMethod"),
                        rs.getObject("cycleDay", Integer.class),
                        null, null, null, null, null, null, 0, 0, null, null),
                residentId, hostelId);

        // totals, oldest-first allocation, and the earliest unpaid due date
        Map<String, Object> money = jdbc.queryForMap("""
                WITH rec AS (
                    SELECT rr.id, rr.due_date, rr.amount,
                           COALESCE((SELECT sum(p.amount) FROM rent_payments p
                                     WHERE p.resident_id = rr.resident_id AND p.hostel_id = rr.hostel_id), 0) AS total_paid,
                           COALESCE(sum(rr.amount) OVER (
                               """ + RentSql.oldestFirstClause("rr") + """
                               ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) AS prior
                    FROM rent_records rr
                    WHERE rr.resident_id = ? AND rr.hostel_id = ?
                ), calc AS (
                    SELECT due_date, amount, LEAST(amount, GREATEST(total_paid - prior, 0)) AS paid
                    FROM rec
                )
                SELECT COALESCE(sum(amount), 0) AS "totalRent",
                       COALESCE(sum(paid), 0) AS "totalPaid",
                       COALESCE(min(due_date) FILTER (WHERE amount > paid), NULL) AS "nextDueDate",
                       COALESCE(sum(amount - paid) FILTER (WHERE amount > paid), 0) AS "amountDue"
                FROM calc
                """, residentId, hostelId);

        BigDecimal totalRent = new BigDecimal(money.get("totalRent").toString());
        BigDecimal amountDue = new BigDecimal(money.get("amountDue").toString());
        // sum(paid) above is capped at each record's amount, so it can never
        // exceed the rent and would report zero credit forever. The real total
        // comes from the payments themselves.
        BigDecimal totalPaid = jdbc.queryForObject(
                "SELECT COALESCE(sum(amount), 0) FROM rent_payments WHERE resident_id = ? AND hostel_id = ?",
                BigDecimal.class, residentId, hostelId);
        if (totalPaid == null) totalPaid = BigDecimal.ZERO;

        BigDecimal deposit = jdbc.queryForObject("""
                SELECT COALESCE(sum(CASE transaction_type
                         WHEN 'COLLECTION' THEN amount
                         WHEN 'DEDUCTION' THEN -amount
                         WHEN 'REFUND' THEN -amount ELSE 0 END), 0)
                FROM security_deposit_transactions
                WHERE resident_id = ? AND hostel_id = ?
                """, BigDecimal.class, residentId, hostelId);

        Integer paymentCount = jdbc.queryForObject(
                "SELECT count(*) FROM rent_payments WHERE resident_id = ? AND hostel_id = ?",
                Integer.class, residentId, hostelId);
        Integer recordCount = jdbc.queryForObject(
                "SELECT count(*) FROM rent_records WHERE resident_id = ? AND hostel_id = ?",
                Integer.class, residentId, hostelId);

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        Long stayDays = base.joinedOn() == null ? null : ChronoUnit.DAYS.between(base.joinedOn(), today);

        return new ResidentDetail(
                base.id(), base.fullName(), base.phoneNumber(), base.email(), base.status(),
                base.joinedOn(), base.checkedOutOn(), base.bedId(), base.bedLabel(), base.roomNumber(), base.roomNote(),
                base.monthlyRent(), base.dailyRate(), base.billingMode(), base.billingMethod(), base.cycleDay(),
                totalRent, totalPaid, amountDue, totalPaid.subtract(totalRent).max(BigDecimal.ZERO),
                deposit == null ? BigDecimal.ZERO : deposit,
                Values.toLocalDate(money.get("nextDueDate")),
                paymentCount == null ? 0 : paymentCount, recordCount == null ? 0 : recordCount,
                stayDays, stayDays == null ? null : stayDays / 30);
    }

    /**
     * Remove a resident created by mistake. Only while nothing financial has
     * happened - once a payment or a deposit exists the record of it must stay,
     * and checking him out is the right answer.
     */
    @DeleteMapping("/residents/{residentId}")
    @Transactional
    public Map<String, Object> deleteResident(Authentication auth,
                                              @RequestHeader("X-Hostel-Id") String hostelHeader,
                                              @PathVariable UUID residentId) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, residentId, false);

        Integer money = jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM rent_payments WHERE resident_id = ? AND hostel_id = ?)
                     + (SELECT count(*) FROM security_deposit_transactions WHERE resident_id = ? AND hostel_id = ?)
                """, Integer.class, residentId, hostelId, residentId, hostelId);
        if (money != null && money > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This resident has payments or deposits recorded - check him out instead");
        }

        jdbc.update("DELETE FROM rent_records WHERE resident_id = ? AND hostel_id = ?", residentId, hostelId);
        jdbc.update("DELETE FROM bed_allocations WHERE resident_id = ? AND hostel_id = ?", residentId, hostelId);
        jdbc.update("DELETE FROM resident_rent_terms WHERE resident_id = ? AND hostel_id = ?", residentId, hostelId);
        jdbc.update("DELETE FROM residents WHERE id = ? AND hostel_id = ?", residentId, hostelId);
        return Map.of("residentId", residentId, "deleted", true);
    }

    @PatchMapping("/residents/{residentId}")
    @Transactional
    public Map<String, Object> updateResident(Authentication auth,
                                              @RequestHeader("X-Hostel-Id") String hostelHeader,
                                              @PathVariable UUID residentId,
                                              @Valid @RequestBody UpdateResidentRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, residentId, false);

        if (request.fullName() != null && request.fullName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Full name cannot be blank");
        }
        String phone = request.phoneNumber() == null ? null
                : request.phoneNumber().replaceAll("[\\s()-]", "");
        if (phone != null && phone.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phone number cannot be blank");
        }
        try {
            return jdbc.queryForMap("""
                    UPDATE residents SET
                        full_name = COALESCE(?, full_name),
                        phone_number = COALESCE(?, phone_number),
                        email = COALESCE(?, email),
                        updated_at = now()
                    WHERE id = ? AND hostel_id = ?
                    RETURNING id, full_name AS "fullName", phone_number AS "phoneNumber", email, status
                    """, request.fullName() == null ? null : request.fullName().trim(),
                    phone, request.email() == null ? null : request.email().trim(),
                    residentId, hostelId);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "That phone number is already used by another resident");
        }
    }

    @PostMapping("/residents/{residentId}/bed-allocations")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> assignBed(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                          @PathVariable UUID residentId, @Valid @RequestBody AssignBedRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, residentId, true);
        jdbc.queryForList("SELECT id FROM beds WHERE id = ? AND hostel_id = ? FOR UPDATE",
                request.bedId(), hostelId);
        Integer available = jdbc.queryForObject("""
                SELECT count(*) FROM beds b
                WHERE b.id = ? AND b.hostel_id = ? AND b.status = 'AVAILABLE'
                  AND NOT EXISTS (SELECT 1 FROM bed_allocations a WHERE a.bed_id = b.id AND a.ended_on IS NULL)
                """, Integer.class, request.bedId(), hostelId);
        if (available == null || available == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That bed is unavailable");
        }
        Integer alreadyAssigned = jdbc.queryForObject(
                "SELECT count(*) FROM bed_allocations WHERE resident_id = ? AND ended_on IS NULL",
                Integer.class, residentId);
        if (alreadyAssigned != null && alreadyAssigned > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Resident already has an active bed allocation");
        }
        jdbc.update("""
                INSERT INTO bed_allocations (hostel_id, resident_id, bed_id, started_on)
                VALUES (?, ?, ?, ?)
                """, hostelId, residentId, request.bedId(), request.startedOn());
        return jdbc.queryForMap("""
                SELECT a.id, a.started_on AS "startedOn", b.id AS "bedId",
                       b.bed_label AS "bedLabel", ro.room_number AS "roomNumber"
                FROM bed_allocations a JOIN beds b ON b.id = a.bed_id
                JOIN rooms ro ON ro.id = b.room_id WHERE a.resident_id = ? AND a.ended_on IS NULL
                """, residentId);
    }

    private static final java.time.ZoneId IST = java.time.ZoneId.of("Asia/Kolkata");

    /**
     * What the settlement would be, without writing anything: it runs the real
     * settlement inside a transaction and rolls it back, so the preview can
     * never drift from what the checkout will do. Keep it that way - do not
     * call settleAtCheckout from here without the rollback.
     */
    @GetMapping("/residents/{residentId}/checkout-preview")
    public Map<String, Object> checkoutPreview(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                               @PathVariable UUID residentId,
                                               @RequestParam(required = false) LocalDate on,
                                               @RequestParam(required = false) BigDecimal charge) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireActiveResident(hostelId, residentId);
        LocalDate checkoutOn = on == null ? LocalDate.now(IST) : on;
        requireCheckoutDate(hostelId, residentId, checkoutOn);
        requireChargeNotNegative(charge);

        Map<String, Object> preview = tx.execute(status -> {
            Map<String, Object> settled = rentRecordService.settleAtCheckout(hostelId, residentId, checkoutOn,
                    null, null, null, null, charge);
            Map<String, Object> out = new java.util.LinkedHashMap<>(settled);
            BigDecimal rent = jdbc.queryForObject(
                    "SELECT COALESCE(sum(amount), 0) FROM rent_records WHERE resident_id = ? AND hostel_id = ?",
                    BigDecimal.class, residentId, hostelId);
            BigDecimal paid = jdbc.queryForObject(
                    "SELECT COALESCE(sum(amount), 0) FROM rent_payments WHERE resident_id = ? AND hostel_id = ?",
                    BigDecimal.class, residentId, hostelId);
            // the preview settled with "keep", so the rent total carries the
            // retained charge - report what was billed for the stay itself
            BigDecimal retained = settled.get("retainedUnusedRent") == null
                    ? BigDecimal.ZERO : new BigDecimal(String.valueOf(settled.get("retainedUnusedRent")));
            BigDecimal billed = rent.subtract(retained);
            out.put("checkedOutOn", checkoutOn);
            out.put("rentBilled", billed);
            out.put("totalPaid", paid);
            out.put("amountDue", billed.subtract(paid).max(BigDecimal.ZERO));
            out.put("unusedRent", paid.subtract(billed).max(BigDecimal.ZERO));
            out.put("depositHeld", depositHeld(hostelId, residentId));
            // every charge still owed, oldest first, so the dialog can show what
            // makes up the rent: "18 Dec - 26 Dec 1,890" + "27 Dec 210"
            // the charges of the cycle being settled, one line each: a cycle
            // split by a rent change is two lines, and both belong to the bill
            // whether he has paid them or not
            List<Map<String, Object>> records = jdbc.queryForList("""
                    WITH ordered AS (
                        SELECT r.period_start::text AS "from", r.period_end::text AS "to",
                               r.amount, r.record_type AS "type", t.cycle_day,
                               COALESCE(sum(r.amount) OVER (
                                   """ + RentSql.oldestFirstClause("r") + """
                                   ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING
                               ), 0) AS prior
                        FROM rent_records r JOIN resident_rent_terms t ON t.id = r.rent_terms_id
                        WHERE r.resident_id = ? AND r.hostel_id = ?
                          AND r.record_type IN ('CYCLE_RENT', 'PRORATION')
                    )
                    SELECT "from", "to", amount, "type", cycle_day,
                           amount - LEAST(amount, GREATEST(? - prior, 0)) AS outstanding
                    FROM ordered
                    ORDER BY "from"
                    """, residentId, hostelId, paid);
            int settledIdx = -1;
            for (int i = 0; i < records.size(); i++) {
                if (checkoutOn.toString().equals(String.valueOf(records.get(i).get("to")))) settledIdx = i;
            }
            List<Map<String, Object>> lines = new java.util.ArrayList<>();
            if (settledIdx >= 0) {
                // walk back through the split halves to the start of the cycle
                int first = settledIdx;
                while (first > 0) {
                    LocalDate startOfRecord = LocalDate.parse(String.valueOf(records.get(first).get("from")));
                    Object cd = records.get(first).get("cycle_day");
                    int cycleDay = cd == null ? 0 : ((Number) cd).intValue();
                    boolean cycleStart = cycleDay > 0
                            && startOfRecord.getDayOfMonth() == Math.min(cycleDay, startOfRecord.lengthOfMonth());
                    if (cycleStart) break;
                    first--;
                }
                for (int i = first; i <= settledIdx; i++) {
                    Map<String, Object> record = records.get(i);
                    Map<String, Object> line = new java.util.LinkedHashMap<>();
                    line.put("from", record.get("from"));
                    line.put("to", record.get("to"));
                    line.put("amount", record.get("amount"));
                    line.put("recordType", record.get("type"));
                    // what is still unpaid on this charge, oldest paid first
                    line.put("outstanding", record.get("outstanding"));
                    // the charge this checkout settles is the one the owner may edit
                    line.put("settled", i == settledIdx);
                    lines.add(line);
                }
            }
            out.put("lines", lines);

            // the bills before the one being settled, newest first: the dialog
            // shows them in an accordion so an old 1,000 does not vanish behind
            // the total
            if (!lines.isEmpty()) {
                out.put("earlierLines", jdbc.query("""
                        WITH ordered AS (
                            SELECT r.period_start::text AS "from", r.period_end::text AS "to",
                                   r.amount, r.record_type AS "type",
                                   COALESCE(sum(r.amount) OVER (
                                       """ + RentSql.oldestFirstClause("r") + """
                                       ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING
                                   ), 0) AS prior
                            FROM rent_records r
                            WHERE r.resident_id = ? AND r.hostel_id = ?
                        )
                        SELECT "from", "to", amount, "type",
                               amount - LEAST(amount, GREATEST(? - prior, 0)) AS outstanding
                        FROM ordered
                        WHERE "to" <= ?
                        ORDER BY "from" DESC
                        """, (rs, rowNum) -> {
                    Map<String, Object> line = new java.util.LinkedHashMap<>();
                    line.put("from", rs.getString("from"));
                    line.put("to", rs.getString("to"));
                    line.put("amount", rs.getBigDecimal("amount"));
                    line.put("recordType", rs.getString("type"));
                    line.put("outstanding", rs.getBigDecimal("outstanding"));
                    return line;
                }, residentId, hostelId, paid, String.valueOf(lines.get(0).get("from"))));
            } else {
                out.put("earlierLines", java.util.List.of());
            }
            status.setRollbackOnly();
            return out;
        });
        return preview;
    }

    @PostMapping("/residents/{residentId}/checkouts")
    @Transactional
    public Map<String, Object> checkOut(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                         @PathVariable UUID residentId, @Valid @RequestBody CheckoutRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireActiveResident(hostelId, residentId, true);
        LocalDate checkoutOn = request.checkedOutOn();
        requireCheckoutDate(hostelId, residentId, checkoutOn);
        requireChargeNotNegative(request.chargeAmount());

        jdbc.update("UPDATE bed_allocations SET ended_on = ? WHERE resident_id = ? AND hostel_id = ? AND ended_on IS NULL",
                checkoutOn, residentId, hostelId);
        jdbc.update("UPDATE residents SET status = 'CHECKED_OUT', checked_out_on = ?, updated_at = now() WHERE id = ?",
                checkoutOn, residentId);

        boolean refundUnused = "REFUND".equalsIgnoreCase(request.unusedRent() == null ? "" : request.unusedRent().trim());
        String refundMethod = request.refundMethod() == null || request.refundMethod().isBlank()
                ? "CASH" : request.refundMethod().trim().toUpperCase();
        if (!Set.of("CASH", "UPI", "BANK_TRANSFER").contains(refundMethod)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Unknown refund method. Use CASH, UPI or BANK_TRANSFER.");
        }

        // charge only the days he was actually there, and close the account:
        // unused rent is refunded or kept as a charge
        Map<String, Object> settlement = rentRecordService.settleAtCheckout(hostelId, residentId, checkoutOn,
                refundUnused, request.refundAmount(), refundMethod, ownerId(auth), request.chargeAmount());

        Map<String, Object> deposit = settleDeposit(auth, hostelId, residentId, checkoutOn, request);

        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("residentId", residentId);
        out.put("status", "CHECKED_OUT");
        out.put("checkedOutOn", checkoutOn);
        out.put("rentDuesRemainPayable", true);
        out.put("settlement", settlement);
        out.put("deposit", deposit);
        return out;
    }

    /** The deposit side of a checkout: clear dues, deduct for damages, leave the rest refundable. */
    private Map<String, Object> settleDeposit(Authentication auth, UUID hostelId, UUID residentId,
                                              LocalDate checkoutOn, CheckoutRequest request) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        BigDecimal held = BigDecimal.ZERO;
        BigDecimal applied = BigDecimal.ZERO;
        BigDecimal deducted = BigDecimal.ZERO;
        if (features(auth).contains(com.system.hms.support.FeatureKeys.SECURITY_DEPOSITS)) {
            held = depositHeld(hostelId, residentId);
            BigDecimal rent = jdbc.queryForObject(
                    "SELECT COALESCE(sum(amount), 0) FROM rent_records WHERE resident_id = ? AND hostel_id = ?",
                    BigDecimal.class, residentId, hostelId);
            BigDecimal paid = jdbc.queryForObject(
                    "SELECT COALESCE(sum(amount), 0) FROM rent_payments WHERE resident_id = ? AND hostel_id = ?",
                    BigDecimal.class, residentId, hostelId);
            BigDecimal due = rent.subtract(paid).max(BigDecimal.ZERO);

            if (Boolean.TRUE.equals(request.useDepositForDues()) && due.signum() > 0 && held.signum() > 0) {
                applied = due.min(held).setScale(2, RoundingMode.HALF_UP);
                depositTransaction(hostelId, residentId, "DEDUCTION", applied, checkoutOn,
                        "Adjusted against rent dues at checkout", ownerId(auth));
                jdbc.update("""
                        INSERT INTO rent_payments
                          (hostel_id, resident_id, amount, payment_date, method, note, recorded_by_owner_id)
                        VALUES (?, ?, ?, ?, 'DEPOSIT', ?, ?)
                        """, hostelId, residentId, applied, checkoutOn,
                        "Deposit adjusted against rent dues", ownerId(auth));
                held = held.subtract(applied);
            }
            if (request.deductAmount() != null && request.deductAmount().signum() > 0 && held.signum() > 0) {
                deducted = request.deductAmount().min(held).setScale(2, RoundingMode.HALF_UP);
                String reason = request.deductReason() == null || request.deductReason().isBlank()
                        ? "Deducted at checkout" : request.deductReason().trim();
                depositTransaction(hostelId, residentId, "DEDUCTION", deducted, checkoutOn, reason, ownerId(auth));
                held = held.subtract(deducted);
            }
        }
        out.put("usedForDues", applied);
        out.put("deducted", deducted);
        out.put("refundable", held.max(BigDecimal.ZERO));
        return out;
    }

    private BigDecimal depositHeld(UUID hostelId, UUID residentId) {
        return jdbc.queryForObject("""
                SELECT COALESCE(sum(CASE transaction_type WHEN 'COLLECTION' THEN amount ELSE -amount END), 0)
                FROM security_deposit_transactions WHERE resident_id = ? AND hostel_id = ?
                """, BigDecimal.class, residentId, hostelId);
    }

    private void depositTransaction(UUID hostelId, UUID residentId, String type, BigDecimal amount,
                                    LocalDate on, String reason, UUID ownerId) {
        jdbc.update("""
                INSERT INTO security_deposit_transactions
                  (hostel_id, resident_id, transaction_type, amount, transaction_date, reason, recorded_by_owner_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, hostelId, residentId, type, amount, on, reason, ownerId);
    }

    /**
     * The resident has to exist and still be living here. Saying "not found"
     * for someone who checked out reads like a bug, so say what happened.
     */
    private void requireActiveResident(UUID hostelId, UUID residentId) {
        requireActiveResident(hostelId, residentId, false);
    }

    /**
     * @param lock true while checking out: the row lock makes two checkouts
     *             arriving together settle once - the second sees CHECKED_OUT
     *             instead of refunding the deposit twice
     */
    private void requireActiveResident(UUID hostelId, UUID residentId, boolean lock) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT status FROM residents WHERE id = ? AND hostel_id = ?" + (lock ? " FOR UPDATE" : ""),
                residentId, hostelId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Resident not found");
        }
        if (!"ACTIVE".equals(String.valueOf(rows.get(0).get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This resident has already checked out.");
        }
    }

    /** What the owner charges for the stay: nothing, or a positive amount. */
    private void requireChargeNotNegative(BigDecimal charge) {
        if (charge != null && charge.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The rent to charge can't be negative.");
        }
    }

    /** Checkout is a date that has happened: not in the future, not before he joined. */
    private void requireCheckoutDate(UUID hostelId, UUID residentId, LocalDate checkoutOn) {
        if (checkoutOn.isAfter(LocalDate.now(IST))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The checkout date can't be after today.");
        }
        LocalDate joinedOn = jdbc.queryForObject(
                "SELECT joined_on FROM residents WHERE id = ? AND hostel_id = ?",
                LocalDate.class, residentId, hostelId);
        if (joinedOn != null && checkoutOn.isBefore(joinedOn)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The checkout date can't be before the day he joined (" + joinedOn + ").");
        }
    }

    // ---- room change --------------------------------------------------------

    @PostMapping("/residents/{residentId}/room-changes")
    @Transactional
    public Map<String, Object> changeRoom(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                          @PathVariable UUID residentId,
                                          @Valid @RequestBody ChangeRoomRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, residentId, true);

        // lock the destination so two owners cannot claim the same bed at once
        jdbc.queryForList("SELECT id FROM beds WHERE id = ? AND hostel_id = ? FOR UPDATE",
                request.bedId(), hostelId);

        Map<String, Object> current = jdbc.queryForList("""
                SELECT bed_id AS "bedId" FROM bed_allocations
                WHERE resident_id = ? AND hostel_id = ? AND ended_on IS NULL
                """, residentId, hostelId).stream().findFirst().orElse(null);
        if (current == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This resident has no bed to change");
        }
        if (request.bedId().equals(current.get("bedId"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Resident is already in that bed");
        }

        Integer free = jdbc.queryForObject("""
                SELECT count(*) FROM beds b
                WHERE b.id = ? AND b.hostel_id = ? AND b.status = 'AVAILABLE'
                  AND NOT EXISTS (SELECT 1 FROM bed_allocations a WHERE a.bed_id = b.id AND a.ended_on IS NULL)
                """, Integer.class, request.bedId(), hostelId);
        if (free == null || free == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That bed is unavailable");
        }

        // Close the old allocation and open the new one on the same day: the
        // move date is when the resident stops occupying the first bed.
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        jdbc.update("""
                UPDATE bed_allocations SET ended_on = ?
                WHERE resident_id = ? AND hostel_id = ? AND ended_on IS NULL
                """, today, residentId, hostelId);
        jdbc.update("""
                INSERT INTO bed_allocations (hostel_id, resident_id, bed_id, started_on)
                VALUES (?, ?, ?, ?)
                """, hostelId, residentId, request.bedId(), today);

        // A different room can mean a different rent. The change takes effect at
        // the next cycle boundary, never mid-cycle: the current period is already
        // billed and stays as it is.
        Map<String, Object> rentChange = null;
        if (request.newMonthlyRent() != null || request.newDailyRate() != null) {
            Map<String, Object> terms = jdbc.queryForMap("""
                    SELECT id, monthly_rent, daily_rate, cycle_day, billing_method, billing_mode
                    FROM resident_rent_terms
                    WHERE resident_id = ? AND hostel_id = ? AND effective_to IS NULL
                    ORDER BY effective_from DESC LIMIT 1
                    """, residentId, hostelId);
            int cycleDay = ((Number) terms.get("cycle_day")).intValue();
            String billingMode = terms.get("billing_mode") == null ? "MONTHLY" : String.valueOf(terms.get("billing_mode"));
            boolean daily = "DAILY".equals(billingMode);
            boolean split = "SPLIT".equalsIgnoreCase(request.rentChange() == null ? "" : request.rentChange());
            // SPLIT: the new rent starts the day he moves, and the cycle already
            // billed is cut in two. NEXT_CYCLE: nothing changes until the boundary.
            // a daily stay has no cycle boundary: its new rate starts today
            boolean startsToday = split || daily;
            LocalDate from = startsToday ? today : nextCycleBoundary(today, cycleDay);
            BigDecimal monthly = daily
                    ? (terms.get("monthly_rent") == null ? null : new BigDecimal(String.valueOf(terms.get("monthly_rent"))))
                    : request.newMonthlyRent();
            BigDecimal dailyRate = daily ? request.newDailyRate() : null;
            if (daily && dailyRate == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A daily stay needs a new daily rate");
            }
            UUID newTermsId = rentTermsWriter.scheduleNewRent(hostelId, residentId, from,
                    monthly, dailyRate, (String) terms.get("billing_method"), cycleDay, billingMode);
            if (startsToday) {
                BigDecimal perDay = daily ? dailyRate : request.prorationRate();
                rentChange = rentRecordService.splitCycleAtMove(hostelId, residentId, today,
                        monthly, newTermsId, perDay, daily ? null : request.oldRate());
            }
        }

        Map<String, Object> moved = new java.util.LinkedHashMap<>(jdbc.queryForMap("""
                SELECT a.started_on AS "startedOn", b.id AS "bedId", b.bed_label AS "bedLabel",
                       ro.room_number AS "roomNumber"
                FROM bed_allocations a
                JOIN beds b ON b.id = a.bed_id
                JOIN rooms ro ON ro.id = b.room_id
                WHERE a.resident_id = ? AND a.hostel_id = ? AND a.ended_on IS NULL
                """, residentId, hostelId));
        if (rentChange != null) moved.put("rentChange", rentChange);
        return moved;
    }

    private LocalDate nextCycleBoundary(LocalDate from, int cycleDay) {
        LocalDate boundary = cycleDate(YearMonth.from(from), cycleDay);
        return boundary.isAfter(from) ? boundary : cycleDate(YearMonth.from(from).plusMonths(1), cycleDay);
    }

    private LocalDate cycleDate(YearMonth month, int day) {
        return month.atDay(Math.min(day, month.lengthOfMonth()));
    }
}
