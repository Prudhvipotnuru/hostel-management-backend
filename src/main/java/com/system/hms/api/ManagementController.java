package com.system.hms.api;

import com.system.hms.rent.RentRecordService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import org.springframework.dao.DuplicateKeyException;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class ManagementController {
    private final JdbcTemplate jdbc;
    private final RentRecordService rentRecordService;

    public ManagementController(JdbcTemplate jdbc, RentRecordService rentRecordService) {
        this.jdbc = jdbc;
        this.rentRecordService = rentRecordService;
    }

    //API for getting list of hostels of logged in owner
    @GetMapping("/hostels")
    public List<Map<String, Object>> listHostels(Authentication auth) {
        return jdbc.queryForList("""
                SELECT id, name, address, currency, time_zone AS "timeZone",
                       default_monthly_rent AS "defaultMonthlyRent",
                       default_daily_rate AS "defaultDailyRate"
                FROM hostels WHERE owner_id = ? ORDER BY name
                """, ownerId(auth));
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

    @GetMapping("/rooms")
    public Map<String, Object> listRooms(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                         @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "20") int size) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        int limit = clampSize(size);
        Long total = jdbc.queryForObject(
                "SELECT count(*) FROM rooms WHERE hostel_id = ?", Long.class, hostelId);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT ro.id, ro.room_number AS "roomNumber", ro.floor_label AS "floorLabel",
                       count(b.id) AS "bedCount",
                       count(a.id) FILTER (WHERE a.id IS NOT NULL) AS "occupiedBeds",
                       count(b.id) FILTER (WHERE b.status = 'AVAILABLE' AND a.id IS NULL) AS "availableBeds"
                FROM rooms ro
                LEFT JOIN beds b ON b.room_id = ro.id AND b.status <> 'INACTIVE'
                LEFT JOIN bed_allocations a ON a.bed_id = b.id AND a.ended_on IS NULL
                WHERE ro.hostel_id = ?
                GROUP BY ro.id ORDER BY ro.room_number
                LIMIT ? OFFSET ?
                """, hostelId, limit, pageOffset(page, limit));
        return pageOf(rows, total == null ? 0 : total, page, limit);
    }

    @PostMapping("/rooms")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> createRoom(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                           @Valid @RequestBody CreateRoomRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        UUID roomId = jdbc.queryForObject("""
                INSERT INTO rooms (hostel_id, room_number, floor_label)
                VALUES (?, ?, ?) RETURNING id
                """, UUID.class, hostelId, request.roomNumber().trim(), request.floorLabel());
        for (int number = 1; number <= request.bedCount(); number++) {
            jdbc.update("INSERT INTO beds (hostel_id, room_id, bed_label) VALUES (?, ?, ?)",
                    hostelId, roomId, "Bed " + number);
        }
        return jdbc.queryForMap("""
                SELECT ro.id, ro.room_number AS "roomNumber", ro.floor_label AS "floorLabel",
                       count(b.id) AS "bedCount", 0 AS "occupiedBeds", count(b.id) AS "availableBeds"
                FROM rooms ro JOIN beds b ON b.room_id = ro.id WHERE ro.id = ?
                GROUP BY ro.id
                """, roomId);
    }

    @PatchMapping("/rooms/{roomId}/beds")
    @Transactional
    public Map<String, Object> changeRoomBedCount(Authentication auth,
            @RequestHeader("X-Hostel-Id") String hostelHeader, @PathVariable UUID roomId,
            @Valid @RequestBody ChangeRoomBedsRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        jdbc.queryForObject("SELECT id FROM rooms WHERE id = ? AND hostel_id = ? FOR UPDATE",
                UUID.class, roomId, hostelId);
        Integer currentCount = jdbc.queryForObject(
                "SELECT count(*) FROM beds WHERE room_id = ? AND status <> 'INACTIVE'", Integer.class, roomId);
        Integer protectedCount = jdbc.queryForObject("""
                SELECT count(*) FROM beds b
                WHERE b.room_id = ? AND b.status <> 'INACTIVE'
                  AND (b.status = 'MAINTENANCE' OR EXISTS (
                      SELECT 1 FROM bed_allocations a WHERE a.bed_id = b.id AND a.ended_on IS NULL
                  ))
                """, Integer.class, roomId);
        int current = currentCount == null ? 0 : currentCount;
        int protectedBeds = protectedCount == null ? 0 : protectedCount;
        int target = request.bedCount();
        if (target < protectedBeds) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The room has " + protectedBeds + " occupied or maintenance beds that cannot be removed");
        }

        if (target < current) {
            jdbc.queryForList("SELECT id FROM beds WHERE room_id = ? AND status <> 'INACTIVE' FOR UPDATE", roomId);
            List<Map<String, Object>> removable = jdbc.queryForList("""
                    SELECT b.id FROM beds b
                    WHERE b.room_id = ? AND b.status = 'AVAILABLE'
                      AND NOT EXISTS (SELECT 1 FROM bed_allocations a WHERE a.bed_id = b.id AND a.ended_on IS NULL)
                    ORDER BY substring(b.bed_label from '[0-9]+$')::int DESC NULLS LAST, b.bed_label DESC
                    LIMIT ?
                    """, roomId, current - target);
            if (removable.size() != current - target) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Only available beds can be removed from a room");
            }
            for (Map<String, Object> bed : removable) {
                jdbc.update("UPDATE beds SET status = 'INACTIVE' WHERE id = ?", bed.get("id"));
            }
        } else if (target > current) {
            int needed = target - current;
            List<Map<String, Object>> inactiveBeds = jdbc.queryForList("""
                    SELECT id FROM beds WHERE room_id = ? AND status = 'INACTIVE'
                    ORDER BY substring(bed_label from '[0-9]+$')::int, bed_label
                    LIMIT ?
                    """, roomId, needed);
            for (Map<String, Object> bed : inactiveBeds) {
                jdbc.update("UPDATE beds SET status = 'AVAILABLE' WHERE id = ?", bed.get("id"));
            }
            needed -= inactiveBeds.size();
            Integer allBedRows = jdbc.queryForObject(
                    "SELECT count(*) FROM beds WHERE room_id = ?", Integer.class, roomId);
            int nextNumber = (allBedRows == null ? 0 : allBedRows) + 1;
            while (needed-- > 0) {
                jdbc.update("INSERT INTO beds (hostel_id, room_id, bed_label) VALUES (?, ?, ?)",
                        hostelId, roomId, "Bed " + nextNumber++);
            }
        }
        return jdbc.queryForMap("""
                SELECT ro.id, ro.room_number AS "roomNumber", ro.floor_label AS "floorLabel",
                       count(b.id) AS "bedCount",
                       count(a.id) FILTER (WHERE a.id IS NOT NULL) AS "occupiedBeds",
                       count(b.id) FILTER (WHERE b.status = 'AVAILABLE' AND a.id IS NULL) AS "availableBeds"
                FROM rooms ro
                LEFT JOIN beds b ON b.room_id = ro.id AND b.status <> 'INACTIVE'
                LEFT JOIN bed_allocations a ON a.bed_id = b.id AND a.ended_on IS NULL
                WHERE ro.id = ? GROUP BY ro.id
                """, roomId);
    }

    @GetMapping("/beds")
    public List<Map<String, Object>> listBeds(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        return jdbc.queryForList("""
                SELECT b.id, b.bed_label AS "bedLabel", b.status, ro.id AS "roomId",
                       ro.room_number AS "roomNumber", r.id AS "residentId", r.full_name AS "residentName"
                FROM beds b JOIN rooms ro ON ro.id = b.room_id
                LEFT JOIN bed_allocations a ON a.bed_id = b.id AND a.ended_on IS NULL
                LEFT JOIN residents r ON r.id = a.resident_id
                WHERE b.hostel_id = ? AND b.status <> 'INACTIVE' ORDER BY ro.room_number, b.bed_label
                """, hostelId);
    }

    @GetMapping("/residents")
    public Map<String, Object> listResidents(Authentication auth,
                                             @RequestHeader("X-Hostel-Id") String hostelHeader,
                                             @RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        int limit = clampSize(size);
        Long total = jdbc.queryForObject(
                "SELECT count(*) FROM residents WHERE hostel_id = ?", Long.class, hostelId);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.id, r.full_name AS "fullName", r.phone_number AS "phoneNumber",
                       r.email, r.status, r.joined_on AS "joinedOn",
                       b.bed_label AS "bedLabel", ro.room_number AS "roomNumber",
                       t.monthly_rent AS "monthlyRent", t.daily_rate AS "dailyRate",
                       t.billing_method AS "billingMethod", t.cycle_day AS "cycleDay"
                FROM residents r
                LEFT JOIN bed_allocations a ON a.resident_id = r.id AND a.ended_on IS NULL
                LEFT JOIN beds b ON b.id = a.bed_id
                LEFT JOIN rooms ro ON ro.id = b.room_id
                LEFT JOIN LATERAL (
                    SELECT monthly_rent, daily_rate, billing_method, cycle_day
                    FROM resident_rent_terms t
                    WHERE t.resident_id = r.id AND t.effective_to IS NULL
                    ORDER BY effective_from DESC LIMIT 1
                ) t ON true
                WHERE r.hostel_id = ?
                ORDER BY r.status, r.full_name
                LIMIT ? OFFSET ?
                """, hostelId, limit, pageOffset(page, limit));
        return pageOf(rows, total == null ? 0 : total, page, limit);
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
        BigDecimal dailyRate = request.dailyRate() == null
                ? (BigDecimal) defaults.get("default_daily_rate") : request.dailyRate();
        if (monthlyRent == null || dailyRate == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Set hostel default rent values or provide resident rent values");
        }

        String method = request.billingMethod().trim().toUpperCase();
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

        String phone = request.phoneNumber().replaceAll("[\\s()-]", "");
        UUID residentId = jdbc.queryForObject("""
                INSERT INTO residents (hostel_id, full_name, phone_number, email, joined_on)
                VALUES (?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, request.fullName().trim(), phone, request.email(), request.joinedOn());
        UUID termsId = jdbc.queryForObject("""
                INSERT INTO resident_rent_terms
                  (hostel_id, resident_id, monthly_rent, daily_rate, billing_method, cycle_day, effective_from)
                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, residentId, monthlyRent, dailyRate, method, cycleDay, request.joinedOn());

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

        rentRecordService.createInitialRecords(hostelId, residentId, termsId, request.joinedOn(),
                method, cycleDay, monthlyRent, dailyRate);
        return jdbc.queryForMap("""
                SELECT id, full_name AS "fullName", phone_number AS "phoneNumber", status,
                       joined_on AS "joinedOn"
                FROM residents WHERE id = ?
                """, residentId);
    }

    // ---- resident detail ----------------------------------------------------
    @GetMapping("/residents/{residentId}")
    public Map<String, Object> residentDetail(Authentication auth,
                                              @RequestHeader("X-Hostel-Id") String hostelHeader,
                                              @PathVariable UUID residentId) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, residentId, false);

        Map<String, Object> detail = new LinkedHashMap<>(jdbc.queryForMap("""
                SELECT r.id, r.full_name AS "fullName", r.phone_number AS "phoneNumber", r.email,
                       r.status, r.joined_on AS "joinedOn", r.checked_out_on AS "checkedOutOn",
                       b.id AS "bedId", b.bed_label AS "bedLabel", ro.room_number AS "roomNumber",
                       t.monthly_rent AS "monthlyRent", t.daily_rate AS "dailyRate",
                       t.billing_method AS "billingMethod", t.cycle_day AS "cycleDay"
                FROM residents r
                LEFT JOIN bed_allocations a ON a.resident_id = r.id AND a.ended_on IS NULL
                LEFT JOIN beds b ON b.id = a.bed_id
                LEFT JOIN rooms ro ON ro.id = b.room_id
                LEFT JOIN LATERAL (
                    SELECT monthly_rent, daily_rate, billing_method, cycle_day
                    FROM resident_rent_terms tt
                    WHERE tt.resident_id = r.id AND tt.effective_to IS NULL
                    ORDER BY tt.effective_from DESC LIMIT 1
                ) t ON true
                WHERE r.id = ? AND r.hostel_id = ?
                """, residentId, hostelId));

        // totals, oldest-first allocation, and the earliest unpaid due date
        Map<String, Object> money = jdbc.queryForMap("""
                WITH rec AS (
                    SELECT rr.id, rr.due_date, rr.amount,
                           COALESCE((SELECT sum(p.amount) FROM rent_payments p
                                     WHERE p.resident_id = rr.resident_id AND p.hostel_id = rr.hostel_id), 0) AS total_paid,
                           COALESCE(sum(rr.amount) OVER (
                               ORDER BY rr.due_date, rr.period_start, rr.created_at, rr.id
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
        BigDecimal totalPaid = new BigDecimal(money.get("totalPaid").toString());
        BigDecimal amountDue = new BigDecimal(money.get("amountDue").toString());
        BigDecimal credit = totalPaid.subtract(totalRent).max(BigDecimal.ZERO);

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

        LocalDate joined = toLocalDate(detail.get("joinedOn"));
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        Long stayDays = joined == null ? null : ChronoUnit.DAYS.between(joined, today);

        detail.put("totalRent", totalRent);
        detail.put("totalPaid", totalPaid);
        detail.put("amountDue", amountDue);
        detail.put("rentCredit", credit);
        detail.put("depositBalance", deposit == null ? BigDecimal.ZERO : deposit);
        detail.put("nextDueDate", money.get("nextDueDate"));
        detail.put("paymentCount", paymentCount);
        detail.put("rentRecordCount", recordCount);
        detail.put("stayDays", stayDays);
        detail.put("stayMonths", stayDays == null ? null : stayDays / 30);
        return detail;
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

    private static LocalDate toLocalDate(Object value) {
        if (value == null) return null;
        if (value instanceof java.sql.Date sqlDate) return sqlDate.toLocalDate();
        if (value instanceof LocalDate localDate) return localDate;
        return LocalDate.parse(value.toString());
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
        BigDecimal transitionAmount = request.dailyRate().multiply(BigDecimal.valueOf(transitionDays))
                .setScale(2, java.math.RoundingMode.HALF_UP);
        return Map.of("residentId", residentId, "effectiveFrom", effectiveFrom, "billingMethod", method,
                "cycleDay", cycleDay, "monthlyRent", request.monthlyRent(), "dailyRate", request.dailyRate(),
                "transitionEndsOn", boundary, "transitionDays", transitionDays, "transitionProration", transitionAmount);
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
        Integer ended = jdbc.update("""
                UPDATE resident_rent_terms SET effective_to = ?
                WHERE resident_id = ? AND hostel_id = ? AND effective_to IS NULL
                """, effectiveFrom, residentId, hostelId);
        if (ended != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Could not find the current rent terms");
        }
        UUID termsId = jdbc.queryForObject("""
                INSERT INTO resident_rent_terms
                  (hostel_id, resident_id, monthly_rent, daily_rate, billing_method, cycle_day, effective_from)
                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, residentId, request.monthlyRent(), request.dailyRate(),
                method, cycleDay, effectiveFrom);
        LocalDate boundary = cycleDate(YearMonth.from(effectiveFrom), cycleDay);
        if (boundary.isBefore(effectiveFrom)) boundary = cycleDate(YearMonth.from(effectiveFrom).plusMonths(1), cycleDay);
        long transitionDays = ChronoUnit.DAYS.between(effectiveFrom, boundary);
        BigDecimal transitionAmount = request.dailyRate().multiply(BigDecimal.valueOf(transitionDays))
                .setScale(2, java.math.RoundingMode.HALF_UP);
        return Map.of("rentTermsId", termsId, "residentId", residentId, "effectiveFrom", effectiveFrom,
                "billingMethod", method, "cycleDay", cycleDay, "monthlyRent", request.monthlyRent(),
                "dailyRate", request.dailyRate(), "transitionEndsOn", boundary,
                "transitionDays", transitionDays, "transitionProration", transitionAmount);
    }

    private LocalDate cycleDate(YearMonth month, int cycleDay) {
        return month.atDay(Math.min(cycleDay, month.lengthOfMonth()));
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

    @PostMapping("/residents/{residentId}/checkouts")
    @Transactional
    public Map<String, Object> checkOut(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                         @PathVariable UUID residentId, @Valid @RequestBody CheckoutRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, residentId, true);
        jdbc.update("UPDATE bed_allocations SET ended_on = ? WHERE resident_id = ? AND hostel_id = ? AND ended_on IS NULL",
                request.checkedOutOn(), residentId, hostelId);
        jdbc.update("UPDATE residents SET status = 'CHECKED_OUT', checked_out_on = ?, updated_at = now() WHERE id = ?",
                request.checkedOutOn(), residentId);
        return Map.of("residentId", residentId, "status", "CHECKED_OUT",
                "checkedOutOn", request.checkedOutOn(), "rentDuesRemainPayable", true);
    }

    @GetMapping("/rent-records")
    public List<Map<String, Object>> rentRecords(Authentication auth,
                                                  @RequestHeader("X-Hostel-Id") String hostelHeader,
                                                  @RequestParam(defaultValue = "false") boolean outstandingOnly) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        var rows = jdbc.queryForList("""
                WITH payment_totals AS (
                    SELECT resident_id, hostel_id, sum(amount) AS total_paid
                    FROM rent_payments WHERE hostel_id = ? GROUP BY resident_id, hostel_id
                ),
                ordered_records AS (
                    SELECT rr.id, rr.resident_id, rr.hostel_id, r.full_name AS resident_name,
                           rr.period_start, rr.period_end, rr.due_date, rr.record_type, rr.amount,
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
                       due_date AS "dueDate", record_type AS "recordType", amount,
                       amount_paid AS "amountPaid", amount - amount_paid AS outstanding
                FROM account_balances
                WHERE NOT ? OR amount > amount_paid
                ORDER BY due_date DESC, resident_name
                """, hostelId, hostelId, outstandingOnly);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        rows.forEach(row -> {
            Object dueValue = row.get("dueDate");
            LocalDate dueDate = dueValue instanceof java.sql.Date sqlDate
                    ? sqlDate.toLocalDate() : LocalDate.parse(dueValue.toString());
            Object outstandingValue = row.get("outstanding");
            boolean paid = outstandingValue instanceof BigDecimal amount && amount.signum() == 0;
            row.put("status", paid ? "PAID"
                    : dueDate.isBefore(today) ? "OVERDUE" : dueDate.equals(today) ? "DUE" : "UPCOMING");
        });
        return rows;
    }

    @GetMapping("/rent-balances")
    public Map<String, Object> rentBalances(Authentication auth,
                                            @RequestHeader("X-Hostel-Id") String hostelHeader,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        int limit = clampSize(size);
        Long total = jdbc.queryForObject(
                "SELECT count(*) FROM residents WHERE hostel_id = ?", Long.class, hostelId);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.id AS "residentId", r.full_name AS "residentName", r.phone_number AS "phoneNumber",
                       r.status,
                       COALESCE(charges.total_charges, 0) AS "totalRent",
                       COALESCE(payments.total_payments, 0) AS "totalPayments",
                       GREATEST(COALESCE(charges.total_charges, 0) - COALESCE(payments.total_payments, 0), 0) AS "amountDue",
                       GREATEST(COALESCE(payments.total_payments, 0) - COALESCE(charges.total_charges, 0), 0) AS "rentCredit"
                FROM residents r
                LEFT JOIN (
                    SELECT resident_id, hostel_id, sum(amount) AS total_charges
                    FROM rent_records WHERE hostel_id = ? GROUP BY resident_id, hostel_id
                ) charges ON charges.resident_id = r.id AND charges.hostel_id = r.hostel_id
                LEFT JOIN (
                    SELECT resident_id, hostel_id, sum(amount) AS total_payments
                    FROM rent_payments WHERE hostel_id = ? GROUP BY resident_id, hostel_id
                ) payments ON payments.resident_id = r.id AND payments.hostel_id = r.hostel_id
                WHERE r.hostel_id = ?
                ORDER BY r.full_name
                LIMIT ? OFFSET ?
                """, hostelId, hostelId, hostelId, limit, pageOffset(page, limit));
        return pageOf(rows, total == null ? 0 : total, page, limit);
    }

    @PostMapping("/payments")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> recordPayment(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                              @Valid @RequestBody PaymentRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, request.residentId(), false);
        UUID ownerId = ownerId(auth);
        UUID paymentId = jdbc.queryForObject("""
                INSERT INTO rent_payments (hostel_id, resident_id, amount, payment_date, method,
                                           reference_number, note, recorded_by_owner_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, request.residentId(), request.amount(), request.paymentDate(),
                request.method().trim().toUpperCase(), request.referenceNumber(), request.note(), ownerId);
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
                       p.amount, p.payment_date AS "paymentDate", p.method,
                       p.reference_number AS "referenceNumber", p.note
                FROM rent_payments p JOIN residents r ON r.id = p.resident_id
                WHERE p.hostel_id = ? AND (?::uuid IS NULL OR p.resident_id = ?)
                ORDER BY p.payment_date DESC, p.created_at DESC
                LIMIT ? OFFSET ?
                """, hostelId, residentId, residentId, limit, pageOffset(page, limit));
        return pageOf(rows, total == null ? 0 : total, page, limit);
    }
    @GetMapping("/residents/{residentId}/deposit-transactions")
    public Map<String, Object> deposits(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                         @PathVariable UUID residentId) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, residentId, false);
        List<Map<String, Object>> transactions = jdbc.queryForList("""
                SELECT id, transaction_type AS "transactionType", amount,
                       transaction_date AS "transactionDate", reason
                FROM security_deposit_transactions
                WHERE resident_id = ? AND hostel_id = ?
                ORDER BY transaction_date DESC, created_at DESC
                """, residentId, hostelId);
        BigDecimal balance = jdbc.queryForObject("""
                SELECT COALESCE(sum(CASE transaction_type WHEN 'COLLECTION' THEN amount ELSE -amount END), 0)
                FROM security_deposit_transactions WHERE resident_id = ? AND hostel_id = ?
                """, BigDecimal.class, residentId, hostelId);
        return Map.of("residentId", residentId, "balance", balance, "transactions", transactions);
    }

    @PostMapping("/residents/{residentId}/deposit-transactions")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> addDepositTransaction(Authentication auth,
            @RequestHeader("X-Hostel-Id") String hostelHeader, @PathVariable UUID residentId,
            @Valid @RequestBody DepositRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, residentId, false);
        String type = request.transactionType().trim().toUpperCase();
        if (!Set.of("COLLECTION", "DEDUCTION", "REFUND").contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported deposit transaction type");
        }
        if (!type.equals("COLLECTION")) {
            if (request.reason() == null || request.reason().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A reason is required for deposit deductions and refunds");
            }
            jdbc.queryForObject("SELECT id FROM residents WHERE id = ? AND hostel_id = ? FOR UPDATE",
                    UUID.class, residentId, hostelId);
            BigDecimal balance = jdbc.queryForObject("""
                    SELECT COALESCE(sum(CASE transaction_type WHEN 'COLLECTION' THEN amount ELSE -amount END), 0)
                    FROM security_deposit_transactions WHERE resident_id = ? AND hostel_id = ?
                    """, BigDecimal.class, residentId, hostelId);
            if (request.amount().compareTo(balance) > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Deposit transaction exceeds the available balance");
            }
        }
        UUID id = jdbc.queryForObject("""
                INSERT INTO security_deposit_transactions
                  (hostel_id, resident_id, transaction_type, amount, transaction_date, reason, recorded_by_owner_id)
                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, residentId, type, request.amount(), request.transactionDate(),
                request.reason(), ownerId(auth));
        return Map.of("id", id, "residentId", residentId, "transactionType", type,
                "amount", request.amount(), "transactionDate", request.transactionDate());
    }

    private UUID ownedHostel(Authentication auth, String hostelHeader) {
        UUID hostelId;
        try {
            hostelId = UUID.fromString(hostelHeader);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "X-Hostel-Id must be a UUID");
        }
        Integer count = jdbc.queryForObject("SELECT count(*) FROM hostels WHERE id = ? AND owner_id = ?",
                Integer.class, hostelId, ownerId(auth));
        if (count == null || count == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Hostel not found");
        }
        return hostelId;
    }

    private UUID ownerId(Authentication auth) {
        return UUID.fromString(auth.getName());
    }

    private void requireResident(UUID hostelId, UUID residentId, boolean mustBeActive) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM residents WHERE id = ? AND hostel_id = ?
                  AND (? = false OR status = 'ACTIVE')
                """, Integer.class, residentId, hostelId, mustBeActive);
        if (count == null || count == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Resident not found");
        }
    }

    // ---- pagination helpers -------------------------------------------------
    private static int clampSize(int size) {
        return Math.min(Math.max(size, 1), 200);
    }

    private static int pageOffset(int page, int size) {
        return Math.max(page, 0) * size;
    }

    private static Map<String, Object> pageOf(List<Map<String, Object>> content, long total, int page, int size) {
        int totalPages = size > 0 ? (int) ((total + size - 1) / size) : 0;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("content", content);
        body.put("page", Math.max(page, 0));
        body.put("size", size);
        body.put("totalElements", total);
        body.put("totalPages", totalPages);
        return body;
    }

    public record CreateHostelRequest(@NotBlank String name, String address,
                                      @DecimalMin("0.00") BigDecimal defaultMonthlyRent,
                                      @DecimalMin("0.00") BigDecimal defaultDailyRate) {
    }
    public record CreateRoomRequest(@NotBlank String roomNumber, String floorLabel,
                                    @NotNull @Min(1) @Max(40) Integer bedCount) {
    }
    public record ChangeRoomBedsRequest(@NotNull @Min(1) @Max(40) Integer bedCount) {
    }
    public record CheckInRequest(@NotBlank String fullName, @NotBlank String phoneNumber,
                                 @Email String email, @NotNull LocalDate joinedOn, UUID bedId,
                                 @NotBlank String billingMethod, Integer cycleDay,
                                 @DecimalMin("0.00") BigDecimal monthlyRent,
                                 @DecimalMin("0.00") BigDecimal dailyRate) {
    }
    public record UpdateResidentRequest(String fullName, String phoneNumber,
                                        @jakarta.validation.constraints.Email String email) {
    }
    public record ChangeRentTermsRequest(@NotBlank String billingMethod, Integer cycleDay, @NotNull @DecimalMin("0.00") BigDecimal monthlyRent, @NotNull @DecimalMin("0.00") BigDecimal dailyRate) {
    }
    public record AssignBedRequest(@NotNull UUID bedId, @NotNull LocalDate startedOn) {
    }
    public record CheckoutRequest(@NotNull LocalDate checkedOutOn) {
    }
    public record PaymentRequest(@NotNull UUID residentId, @NotNull @DecimalMin(value = "0.01") BigDecimal amount,
                                 @NotNull LocalDate paymentDate, @NotBlank String method,
                                 String referenceNumber, String note) {
    }
    public record DepositRequest(@NotBlank String transactionType, @NotNull @DecimalMin(value = "0.01") BigDecimal amount,
                                 @NotNull LocalDate transactionDate, String reason) {
    }
}
