package com.system.hms.api;

import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import com.system.hms.support.HostelAccess;
import com.system.hms.support.Values;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.UUID;
import com.system.hms.api.dto.*;

/** Rent records, balances, payments and rent terms. */
@RestController
@RequestMapping("/api/v1")
public class RentController extends ApiSupport {
    private final JdbcTemplate jdbc;

    public RentController(JdbcTemplate jdbc, HostelAccess hostelAccess) {
        super(hostelAccess);
        this.jdbc = jdbc;
    }

    @PostMapping("/residents/{residentId}/rent-terms/preview")
    public Map<String, Object> previewRentTerms(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                                  @PathVariable UUID residentId,
                                                  @Valid @RequestBody ChangeRentTermsRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, residentId, true);
        LocalDate joinedOn = jdbc.queryForObject(
                "SELECT joined_on FROM residents WHERE id = ? AND hostel_id = ?", LocalDate.class, residentId, hostelId);
        LocalDate effectiveFrom = jdbc.queryForObject(
                "SELECT max(period_end) FROM rent_records WHERE resident_id = ? AND hostel_id = ?",
                LocalDate.class, residentId, hostelId);
        if (effectiveFrom == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Resident needs an initial rent record before terms can change");
        }
        String method = request.billingMethod().trim().toUpperCase();
        int cycleDay = switch (method) {
            case "JOINING_DATE" -> joinedOn.getDayOfMonth();
            case "FIRST_OF_MONTH" -> 1;
            case "CUSTOM_DAY" -> {
                if (request.cycleDay() == null || request.cycleDay() < 1 || request.cycleDay() > 31) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Custom billing requires a day from 1 to 31");
                }
                yield request.cycleDay();
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported billing method");
        };
        LocalDate boundary = cycleDate(YearMonth.from(effectiveFrom), cycleDay);
        if (boundary.isBefore(effectiveFrom)) boundary = cycleDate(YearMonth.from(effectiveFrom).plusMonths(1), cycleDay);
        long transitionDays = ChronoUnit.DAYS.between(effectiveFrom, boundary);
        BigDecimal derivedRate = com.system.hms.rent.Proration.derivedRate(request.monthlyRent());
        BigDecimal rateUsed = request.dailyRate() != null ? request.dailyRate() : derivedRate;
        BigDecimal transitionAmount = com.system.hms.rent.Proration.amount(request.monthlyRent(), rateUsed, transitionDays);
        Map<String, Object> preview = new java.util.LinkedHashMap<>();
        preview.put("residentId", residentId);
        preview.put("effectiveFrom", effectiveFrom);
        preview.put("billingMethod", method);
        preview.put("cycleDay", cycleDay);
        preview.put("monthlyRent", request.monthlyRent());
        preview.put("dailyRate", request.dailyRate());
        preview.put("transitionEndsOn", boundary);
        preview.put("transitionDays", transitionDays);
        preview.put("derivedRate", derivedRate);
        preview.put("rateUsed", rateUsed);
        preview.put("transitionProration", transitionAmount);
        return preview;
    }

    @PatchMapping("/residents/{residentId}/rent-terms")
    @Transactional
    public Map<String, Object> changeRentTerms(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                                @PathVariable UUID residentId,
                                                @Valid @RequestBody ChangeRentTermsRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, residentId, true);
        LocalDate joinedOn = jdbc.queryForObject(
                "SELECT joined_on FROM residents WHERE id = ? AND hostel_id = ?", LocalDate.class, residentId, hostelId);
        LocalDate effectiveFrom = jdbc.queryForObject(
                "SELECT max(period_end) FROM rent_records WHERE resident_id = ? AND hostel_id = ?",
                LocalDate.class, residentId, hostelId);
        if (effectiveFrom == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Resident needs an initial rent record before terms can change");
        }
        String method = request.billingMethod().trim().toUpperCase();
        int cycleDay = switch (method) {
            case "JOINING_DATE" -> joinedOn.getDayOfMonth();
            case "FIRST_OF_MONTH" -> 1;
            case "CUSTOM_DAY" -> {
                if (request.cycleDay() == null || request.cycleDay() < 1 || request.cycleDay() > 31) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Custom billing requires a day from 1 to 31");
                }
                yield request.cycleDay();
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported billing method");
        };
        String billingMode = jdbc.queryForObject("""
                SELECT billing_mode FROM resident_rent_terms
                WHERE resident_id = ? AND hostel_id = ? AND effective_to IS NULL
                ORDER BY effective_from DESC LIMIT 1
                """, String.class, residentId, hostelId);
        Integer ended = jdbc.update("""
                UPDATE resident_rent_terms SET effective_to = ?
                WHERE resident_id = ? AND hostel_id = ? AND effective_to IS NULL
                """, effectiveFrom, residentId, hostelId);
        if (ended != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Could not find the current rent terms");
        }
        // the per-day rate is optional: a caller that only changes the monthly
        // rent gets monthly / 30 rather than a NOT NULL failure
        BigDecimal derivedRate = com.system.hms.rent.Proration.derivedRate(request.monthlyRent());
        BigDecimal rateUsed = request.dailyRate() != null ? request.dailyRate() : derivedRate;
        // a daily stay stays daily - the terms change only moves its numbers
        UUID termsId = jdbc.queryForObject("""
                INSERT INTO resident_rent_terms
                  (hostel_id, resident_id, monthly_rent, daily_rate, billing_method, cycle_day, effective_from, billing_mode)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, residentId, request.monthlyRent(), rateUsed,
                method, cycleDay, effectiveFrom, billingMode == null ? "MONTHLY" : billingMode);
        LocalDate boundary = cycleDate(YearMonth.from(effectiveFrom), cycleDay);
        if (boundary.isBefore(effectiveFrom)) boundary = cycleDate(YearMonth.from(effectiveFrom).plusMonths(1), cycleDay);
        long transitionDays = ChronoUnit.DAYS.between(effectiveFrom, boundary);
        BigDecimal transitionAmount = com.system.hms.rent.Proration.amount(request.monthlyRent(), rateUsed, transitionDays);
        Map<String, Object> changed = new java.util.LinkedHashMap<>();
        changed.put("rentTermsId", termsId);
        changed.put("residentId", residentId);
        changed.put("effectiveFrom", effectiveFrom);
        changed.put("billingMethod", method);
        changed.put("cycleDay", cycleDay);
        changed.put("monthlyRent", request.monthlyRent());
        changed.put("dailyRate", request.dailyRate());
        changed.put("transitionEndsOn", boundary);
        changed.put("transitionDays", transitionDays);
        changed.put("derivedRate", derivedRate);
        changed.put("rateUsed", rateUsed);
        changed.put("transitionProration", transitionAmount);
        return changed;
    }

    private LocalDate cycleDate(YearMonth month, int cycleDay) {
        return month.atDay(Math.min(cycleDay, month.lengthOfMonth()));
    }

    @GetMapping("/rent-records")
    public List<RentRecord> rentRecords(Authentication auth,
                                                  @RequestHeader("X-Hostel-Id") String hostelHeader,
                                                  @RequestParam(defaultValue = "false") boolean outstandingOnly) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        return jdbc.query("""
                WITH payment_totals AS (
                    SELECT resident_id, hostel_id, sum(amount) AS total_paid
                    FROM rent_payments WHERE hostel_id = ? GROUP BY resident_id, hostel_id
                ),
                ordered_records AS (
                    SELECT rr.id, rr.resident_id, rr.hostel_id, r.full_name AS resident_name,
                           rr.period_start, rr.period_end, rr.due_date, rr.record_type, rr.amount, rr.created_at,
                           rr.calculation_details ->> 'kind' AS kind,
                           COALESCE(p.total_paid, 0) AS total_paid,
                           COALESCE(sum(rr.amount) OVER (
                               PARTITION BY rr.resident_id ORDER BY rr.due_date, rr.period_start, rr.created_at, rr.id
                               ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING
                           ), 0) AS prior_charges
                    FROM rent_records rr
                    JOIN residents r ON r.id = rr.resident_id
                    LEFT JOIN payment_totals p ON p.resident_id = rr.resident_id AND p.hostel_id = rr.hostel_id
                    WHERE rr.hostel_id = ?
                ),
                account_balances AS (
                    SELECT *,
                           LEAST(amount, GREATEST(total_paid - prior_charges, 0)) AS amount_paid
                    FROM ordered_records
                )
                SELECT id, resident_id AS "residentId", resident_name AS "residentName",
                       period_start AS "periodStart", period_end AS "periodEnd",
                       due_date AS "dueDate", record_type AS "recordType", kind, amount,
                       amount_paid AS "amountPaid", amount - amount_paid AS outstanding,
                       created_at AS "createdAt"
                FROM account_balances
                WHERE NOT ? OR amount > amount_paid
                ORDER BY due_date DESC, resident_name
                """, (rs, rowNum) -> {
                    LocalDate dueDate = rs.getObject("dueDate", LocalDate.class);
                    BigDecimal outstanding = rs.getBigDecimal("outstanding");
                    String status = outstanding != null && outstanding.signum() == 0
                            ? "PAID"
                            : dueDate.isBefore(today) ? "OVERDUE"
                            : dueDate.equals(today) ? "DUE" : "UPCOMING";
                    return new RentRecord(
                            rs.getObject("id", UUID.class),
                            rs.getObject("residentId", UUID.class),
                            rs.getString("residentName"),
                            rs.getObject("periodStart", LocalDate.class),
                            rs.getObject("periodEnd", LocalDate.class),
                            dueDate,
                            rs.getString("recordType"),
                            rs.getString("kind"),
                            rs.getBigDecimal("amount"),
                            rs.getBigDecimal("amountPaid"),
                            outstanding,
                            status,
                            rs.getObject("createdAt", java.time.OffsetDateTime.class));
                }, hostelId, hostelId, outstandingOnly);
    }

    @GetMapping("/rent-balances")
    public Map<String, Object> rentBalances(Authentication auth,
                                            @RequestHeader("X-Hostel-Id") String hostelHeader,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "20") int size,
                                            @RequestParam(defaultValue = "all") String filter) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        int limit = clampSize(size);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.id AS "residentId", r.full_name AS "residentName", r.phone_number AS "phoneNumber",
                       r.status,
                       COALESCE(charges.total_charges, 0) AS "totalRent",
                       COALESCE(payments.total_payments, 0) AS "totalPayments",
                       GREATEST(COALESCE(charges.total_charges, 0) - COALESCE(payments.total_payments, 0), 0) AS "amountDue",
                       GREATEST(COALESCE(payments.total_payments, 0) - COALESCE(charges.total_charges, 0), 0) AS "rentCredit",
                       nextdue.next_due_date::text AS "nextDueDate",
                       cycle.next_cycle_date::text AS "nextCycleDate"
                FROM residents r
                LEFT JOIN (
                    SELECT resident_id, hostel_id, sum(amount) AS total_charges
                    FROM rent_records WHERE hostel_id = ? GROUP BY resident_id, hostel_id
                ) charges ON charges.resident_id = r.id AND charges.hostel_id = r.hostel_id
                LEFT JOIN (
                    SELECT resident_id, hostel_id, sum(amount) AS total_payments
                    FROM rent_payments WHERE hostel_id = ? GROUP BY resident_id, hostel_id
                ) payments ON payments.resident_id = r.id AND payments.hostel_id = r.hostel_id
                -- the earliest record that is still unpaid, allocated oldest-first
                -- like every other balance figure, so the date matches the amount
                LEFT JOIN LATERAL (
                    SELECT min(d.due_date) AS next_due_date
                    FROM (
                        SELECT rr.due_date, rr.amount,
                               LEAST(rr.amount, GREATEST(
                                   COALESCE(pay.total_paid, 0) - COALESCE(sum(rr.amount) OVER (
                                       ORDER BY rr.due_date, rr.period_start, rr.created_at, rr.id
                                       ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0), 0)) AS paid
                        FROM rent_records rr
                        LEFT JOIN (
                            SELECT resident_id, hostel_id, sum(amount) AS total_paid
                            FROM rent_payments WHERE hostel_id = r.hostel_id
                            GROUP BY resident_id, hostel_id
                        ) pay ON pay.resident_id = rr.resident_id AND pay.hostel_id = rr.hostel_id
                        WHERE rr.resident_id = r.id AND rr.hostel_id = r.hostel_id
                    ) d
                    WHERE d.amount > d.paid
                ) nextdue ON true
                -- when the next charge lands, which is what the owner chases before
                -- it is raised; an unpaid charge is always already past its due date
                LEFT JOIN LATERAL (
                    SELECT max(rr.period_end) AS next_cycle_date
                    FROM rent_records rr
                    WHERE rr.resident_id = r.id AND rr.hostel_id = r.hostel_id
                      AND rr.record_type <> 'OPENING_BALANCE'
                ) cycle ON true
                WHERE r.hostel_id = ?
                ORDER BY r.full_name
                """, hostelId, hostelId, hostelId);
        return pageBalances(rows, filter, page, limit);
    }

    private static final BigDecimal MAX_PAYMENT = new BigDecimal("100000");

    @PostMapping("/payments")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> recordPayment(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                              @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyHeader,
                                              @Valid @RequestBody PaymentRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, request.residentId(), false);

        // one key per filled form: a retry or a double tap finds the same payment
        UUID idempotencyKey = null;
        if (idempotencyHeader != null && !idempotencyHeader.isBlank()) {
            try {
                idempotencyKey = UUID.fromString(idempotencyHeader.trim());
            } catch (IllegalArgumentException invalid) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Idempotency-Key must be a UUID");
            }
        }

        // The database would refuse these too, but as a constraint violation that
        // surfaces as "conflicts with existing records". Say what is actually wrong.
        String method = request.method().trim().toUpperCase();
        if (!Set.of("CASH", "UPI", "BANK_TRANSFER").contains(method)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Unknown payment method. Use CASH, UPI or BANK_TRANSFER.");
        }
        if (request.amount().compareTo(MAX_PAYMENT) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Payment amount looks wrong. Check it and try again.");
        }
        Map<String, Object> resident = jdbc.queryForMap(
                "SELECT joined_on, status FROM residents WHERE id = ? AND hostel_id = ?",
                request.residentId(), hostelId);
        LocalDate joinedOn = Values.toLocalDate(resident.get("joined_on"));
        if (request.paymentDate().isBefore(joinedOn)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Payment date is before the resident joined (" + joinedOn + ").");
        }
        if (request.paymentDate().isAfter(LocalDate.now(ZoneId.of("Asia/Kolkata")))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Payment date is in the future.");
        }
        // a resident who left owing money can still pay it - that is the whole
        // point of keeping him in the dues list after checkout
        if ("DELETED".equals(String.valueOf(resident.get("status")))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "This resident was removed. Payments cannot be recorded for them.");
        }

        UUID ownerId = ownerId(auth);
        List<UUID> inserted = jdbc.queryForList("""
                INSERT INTO rent_payments (hostel_id, resident_id, amount, payment_date, method,
                                           reference_number, note, recorded_by_owner_id, idempotency_key)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (idempotency_key) DO NOTHING
                RETURNING id
                """, UUID.class, hostelId, request.residentId(), request.amount(), request.paymentDate(),
                method, request.referenceNumber(), request.note(), ownerId, idempotencyKey);
        // a repeat of the same form inserted nothing: hand back the payment it made
        UUID paymentId = inserted.isEmpty()
                ? jdbc.queryForObject("SELECT id FROM rent_payments WHERE idempotency_key = ?",
                        UUID.class, idempotencyKey)
                : inserted.getFirst();
        BigDecimal totalRent = jdbc.queryForObject(
                "SELECT COALESCE(sum(amount), 0) FROM rent_records WHERE resident_id = ? AND hostel_id = ?",
                BigDecimal.class, request.residentId(), hostelId);
        BigDecimal totalPayments = jdbc.queryForObject(
                "SELECT COALESCE(sum(amount), 0) FROM rent_payments WHERE resident_id = ? AND hostel_id = ?",
                BigDecimal.class, request.residentId(), hostelId);
        BigDecimal balance = totalRent.subtract(totalPayments);
        return Map.of("paymentId", paymentId, "residentId", request.residentId(),
                "amount", request.amount(), "amountDue", balance.max(BigDecimal.ZERO),
                "rentCredit", balance.negate().max(BigDecimal.ZERO), "paymentDate", request.paymentDate());
    }

    @GetMapping("/payments")
    public Map<String, Object> payments(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                        @RequestParam(required = false) UUID residentId,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "20") int size) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        if (residentId != null) requireResident(hostelId, residentId, false);
        int limit = clampSize(size);
        Long total = jdbc.queryForObject("""
                SELECT count(*) FROM rent_payments p
                WHERE p.hostel_id = ? AND (?::uuid IS NULL OR p.resident_id = ?)
                """, Long.class, hostelId, residentId, residentId);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT p.id, p.resident_id AS "residentId", r.full_name AS "residentName",
                       p.amount, p.payment_date::text AS "paymentDate", p.created_at AS "createdAt", p.method,
                       p.reference_number AS "referenceNumber", p.note
                FROM rent_payments p JOIN residents r ON r.id = p.resident_id
                WHERE p.hostel_id = ? AND (?::uuid IS NULL OR p.resident_id = ?)
                ORDER BY p.payment_date DESC, p.created_at DESC
                LIMIT ? OFFSET ?
                """, hostelId, residentId, residentId, limit, pageOffset(page, limit));
        return pageOf(rows, total == null ? 0 : total, page, limit);
    }

    /**
     * Filters, counts and pages the balances in one place.
     *
     * <p>The counts have to cover every resident, not the current page: a badge
     * that says "1" when three people qualify is worse than no badge.
     */
    private Map<String, Object> pageBalances(List<Map<String, Object>> all, String filter,
                                             int page, int limit) {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("all", all.size());
        counts.put("due", all.stream().filter(this::owes).count());
        counts.put("credit", all.stream().filter(this::hasCredit).count());
        counts.put("clear", all.stream().filter(b -> !owes(b) && !hasCredit(b)).count());
        counts.put("soon", all.stream().filter(b -> isDueSoon(b, today)).count());

        List<Map<String, Object>> filtered = switch (filter == null ? "all" : filter) {
            case "due" -> all.stream().filter(this::owes).toList();
            case "credit" -> all.stream().filter(this::hasCredit).toList();
            case "clear" -> all.stream().filter(b -> !owes(b) && !hasCredit(b)).toList();
            case "soon" -> all.stream()
                    .filter(b -> isDueSoon(b, today))
                    // soonest first: the next person to chase is at the top
                    .sorted(Comparator.comparing(b -> String.valueOf(b.get("nextCycleDate"))))
                    .toList();
            default -> all;
        };

        int from = Math.min(pageOffset(page, limit), filtered.size());
        int to = Math.min(from + limit, filtered.size());
        Map<String, Object> result = new LinkedHashMap<>(
                pageOf(filtered.subList(from, to), filtered.size(), page, limit));
        result.put("counts", counts);
        return result;
    }

    private boolean owes(Map<String, Object> balance) {
        return dec(balance.get("amountDue")).signum() > 0;
    }

    private boolean hasCredit(Map<String, Object> balance) {
        return dec(balance.get("rentCredit")).signum() > 0;
    }

    /** Up to date, and the next cycle starts within a week: ask them in advance. */
    private boolean isDueSoon(Map<String, Object> balance, LocalDate today) {
        if (owes(balance)) return false;
        // a resident who has checked out has nothing more to bill - his unpaid
        // dues stay in the dues list, but he is not "next to pay"
        if ("CHECKED_OUT".equals(String.valueOf(balance.get("status")))) return false;
        Object value = balance.get("nextCycleDate");
        if (value == null) return false;
        LocalDate next = LocalDate.parse(value.toString().substring(0, 10));
        long days = ChronoUnit.DAYS.between(today, next);
        return days >= 0 && days <= 7;
    }

    private static BigDecimal dec(Object value) {
        return value == null ? BigDecimal.ZERO : new BigDecimal(value.toString());
    }
}
