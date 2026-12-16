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
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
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

    @GetMapping("/hostels")
    public List<Map<String, Object>> listHostels(Authentication auth) {
        return jdbc.queryForList("""
                SELECT id, name, address, currency, time_zone AS "timeZone",
                       default_monthly_rent AS "defaultMonthlyRent",
                       default_daily_rate AS "defaultDailyRate"
                FROM hostels WHERE owner_id = ? ORDER BY name
                """, ownerId(auth));
    }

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
                SELECT COALESCE(sum(rr.amount - COALESCE(a.paid, 0)), 0)
                FROM rent_records rr
                LEFT JOIN (
                    SELECT rent_record_id, sum(amount) AS paid
                    FROM rent_payment_allocations GROUP BY rent_record_id
                ) a ON a.rent_record_id = rr.id
                WHERE rr.hostel_id = ? AND rr.due_date <= current_date
                  AND rr.amount > COALESCE(a.paid, 0)
                """, BigDecimal.class, hostelId);
        return Map.of("totalResidents", residents, "occupiedBeds", occupied,
                "availableBeds", availableBeds, "totalBeds", beds,
                "occupancyPercent", beds == 0 ? 0 : Math.round(occupied * 100.0 / beds),
                "rentCollectedThisMonth", collection, "rentDues", dues,
                "currency", "INR", "periodStart", monthStart, "periodEnd", nextMonth);
    }

    @GetMapping("/rooms")
    public List<Map<String, Object>> listRooms(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        return jdbc.queryForList("""
                SELECT ro.id, ro.room_number AS "roomNumber", ro.floor_label AS "floorLabel",
                       count(b.id) AS "bedCount",
                       count(a.id) FILTER (WHERE a.id IS NOT NULL) AS "occupiedBeds",
                       count(b.id) FILTER (WHERE b.status = 'AVAILABLE' AND a.id IS NULL) AS "availableBeds"
                FROM rooms ro
                LEFT JOIN beds b ON b.room_id = ro.id AND b.status <> 'INACTIVE'
                LEFT JOIN bed_allocations a ON a.bed_id = b.id AND a.ended_on IS NULL
                WHERE ro.hostel_id = ?
                GROUP BY ro.id ORDER BY ro.room_number
                """, hostelId);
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

    @GetMapping("/beds")
    public List<Map<String, Object>> listBeds(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        return jdbc.queryForList("""
                SELECT b.id, b.bed_label AS "bedLabel", b.status, ro.id AS "roomId",
                       ro.room_number AS "roomNumber", r.id AS "residentId", r.full_name AS "residentName"
                FROM beds b JOIN rooms ro ON ro.id = b.room_id
                LEFT JOIN bed_allocations a ON a.bed_id = b.id AND a.ended_on IS NULL
                LEFT JOIN residents r ON r.id = a.resident_id
                WHERE b.hostel_id = ? ORDER BY ro.room_number, b.bed_label
                """, hostelId);
    }

    @GetMapping("/residents")
    public List<Map<String, Object>> listResidents(Authentication auth,
                                                   @RequestHeader("X-Hostel-Id") String hostelHeader) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        return jdbc.queryForList("""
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
                """, hostelId);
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
                SELECT rr.id, rr.resident_id AS "residentId", r.full_name AS "residentName",
                       rr.period_start AS "periodStart", rr.period_end AS "periodEnd",
                       rr.due_date AS "dueDate", rr.record_type AS "recordType", rr.amount,
                       COALESCE(sum(a.amount), 0) AS "amountPaid",
                       rr.amount - COALESCE(sum(a.amount), 0) AS outstanding
                FROM rent_records rr JOIN residents r ON r.id = rr.resident_id
                LEFT JOIN rent_payment_allocations a ON a.rent_record_id = rr.id
                WHERE rr.hostel_id = ?
                GROUP BY rr.id, r.full_name
                HAVING NOT ? OR rr.amount > COALESCE(sum(a.amount), 0)
                ORDER BY rr.due_date DESC, r.full_name
                """, hostelId, outstandingOnly);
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

    @PostMapping("/payments")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> recordPayment(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                              @Valid @RequestBody PaymentRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        requireResident(hostelId, request.residentId(), false);
        List<AllocationInput> allocations = request.allocations() == null ? List.of() : request.allocations();
        BigDecimal totalAllocated = allocations.stream().map(AllocationInput::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (totalAllocated.compareTo(request.amount()) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Allocations exceed the payment amount");
        }
        Set<UUID> uniqueRecords = new HashSet<>();
        for (AllocationInput allocation : allocations) {
            if (!uniqueRecords.add(allocation.rentRecordId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A rent record may appear once per payment");
            }
            List<Map<String, Object>> matchingRecords = jdbc.queryForList("""
                    SELECT amount FROM rent_records
                    WHERE id = ? AND resident_id = ? AND hostel_id = ? FOR UPDATE
                    """, allocation.rentRecordId(), request.residentId(), hostelId);
            if (matchingRecords.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rent record not found for this resident");
            }
            BigDecimal recordAmount = (BigDecimal) matchingRecords.getFirst().get("amount");
            BigDecimal alreadyPaid = jdbc.queryForObject("""
                    SELECT COALESCE(sum(amount), 0) FROM rent_payment_allocations WHERE rent_record_id = ?
                    """, BigDecimal.class, allocation.rentRecordId());
            if (alreadyPaid.add(allocation.amount()).compareTo(recordAmount) > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Allocation exceeds rent record outstanding");
            }
        }

        UUID ownerId = ownerId(auth);
        UUID paymentId = jdbc.queryForObject("""
                INSERT INTO rent_payments (hostel_id, resident_id, amount, payment_date, method,
                                           reference_number, note, recorded_by_owner_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, request.residentId(), request.amount(), request.paymentDate(),
                request.method().trim().toUpperCase(), request.referenceNumber(), request.note(), ownerId);
        for (AllocationInput allocation : allocations) {
            jdbc.update("""
                    INSERT INTO rent_payment_allocations (hostel_id, resident_id, payment_id, rent_record_id, amount)
                    VALUES (?, ?, ?, ?, ?)
                    """, hostelId, request.residentId(), paymentId, allocation.rentRecordId(), allocation.amount());
        }
        return Map.of("paymentId", paymentId, "residentId", request.residentId(),
                "amount", request.amount(), "allocatedAmount", totalAllocated,
                "rentCredit", request.amount().subtract(totalAllocated), "paymentDate", request.paymentDate());
    }

    @PostMapping("/payments/{paymentId}/allocations")
    @Transactional
    public Map<String, Object> allocateRentCredit(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                                   @PathVariable UUID paymentId,
                                                   @Valid @RequestBody CreditAllocationRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        List<Map<String, Object>> paymentRows = jdbc.queryForList("""
                SELECT id, resident_id, amount FROM rent_payments
                WHERE id = ? AND hostel_id = ? FOR UPDATE
                """, paymentId, hostelId);
        if (paymentRows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        }
        Map<String, Object> payment = paymentRows.getFirst();
        UUID residentId = (UUID) payment.get("resident_id");
        BigDecimal paymentAmount = (BigDecimal) payment.get("amount");
        BigDecimal alreadyAllocated = jdbc.queryForObject(
                "SELECT COALESCE(sum(amount), 0) FROM rent_payment_allocations WHERE payment_id = ?",
                BigDecimal.class, paymentId);
        BigDecimal availableCredit = paymentAmount.subtract(alreadyAllocated);
        BigDecimal newAllocationTotal = request.allocations().stream().map(AllocationInput::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (newAllocationTotal.compareTo(availableCredit) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Allocations exceed the available rent credit");
        }
        Set<UUID> uniqueRecords = new HashSet<>();
        for (AllocationInput allocation : request.allocations()) {
            if (!uniqueRecords.add(allocation.rentRecordId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A rent record may appear once per allocation request");
            }
            List<Map<String, Object>> rentRows = jdbc.queryForList("""
                    SELECT amount FROM rent_records
                    WHERE id = ? AND resident_id = ? AND hostel_id = ? FOR UPDATE
                    """, allocation.rentRecordId(), residentId, hostelId);
            if (rentRows.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rent record not found for this resident");
            }
            BigDecimal recordAmount = (BigDecimal) rentRows.getFirst().get("amount");
            BigDecimal recordPaid = jdbc.queryForObject("""
                    SELECT COALESCE(sum(amount), 0) FROM rent_payment_allocations WHERE rent_record_id = ?
                    """, BigDecimal.class, allocation.rentRecordId());
            if (recordPaid.add(allocation.amount()).compareTo(recordAmount) > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Allocation exceeds rent record outstanding");
            }
        }
        for (AllocationInput allocation : request.allocations()) {
            jdbc.update("""
                    INSERT INTO rent_payment_allocations (hostel_id, resident_id, payment_id, rent_record_id, amount)
                    VALUES (?, ?, ?, ?, ?)
                    """, hostelId, residentId, paymentId, allocation.rentRecordId(), allocation.amount());
        }
        return Map.of("paymentId", paymentId, "allocatedAmount", alreadyAllocated.add(newAllocationTotal),
                "rentCredit", availableCredit.subtract(newAllocationTotal));
    }
    @GetMapping("/payments")
    public List<Map<String, Object>> payments(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                               @RequestParam(required = false) UUID residentId) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        if (residentId != null) requireResident(hostelId, residentId, false);
        return jdbc.queryForList("""
                SELECT p.id, p.resident_id AS "residentId", r.full_name AS "residentName",
                       p.amount, p.payment_date AS "paymentDate", p.method, p.reference_number AS "referenceNumber",
                       COALESCE(sum(a.amount), 0) AS "allocatedAmount",
                       p.amount - COALESCE(sum(a.amount), 0) AS "rentCredit"
                FROM rent_payments p JOIN residents r ON r.id = p.resident_id
                LEFT JOIN rent_payment_allocations a ON a.payment_id = p.id
                WHERE p.hostel_id = ? AND (?::uuid IS NULL OR p.resident_id = ?)
                GROUP BY p.id, r.full_name ORDER BY p.payment_date DESC, p.created_at DESC
                """, hostelId, residentId, residentId);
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

    public record CreateHostelRequest(@NotBlank String name, String address,
                                      @DecimalMin("0.00") BigDecimal defaultMonthlyRent,
                                      @DecimalMin("0.00") BigDecimal defaultDailyRate) {
    }
    public record CreateRoomRequest(@NotBlank String roomNumber, String floorLabel,
                                    @NotNull @Min(1) @Max(40) Integer bedCount) {
    }
    public record CheckInRequest(@NotBlank String fullName, @NotBlank String phoneNumber,
                                 @Email String email, @NotNull LocalDate joinedOn, UUID bedId,
                                 @NotBlank String billingMethod, Integer cycleDay,
                                 @DecimalMin("0.00") BigDecimal monthlyRent,
                                 @DecimalMin("0.00") BigDecimal dailyRate) {
    }
    public record ChangeRentTermsRequest(@NotBlank String billingMethod, Integer cycleDay, @NotNull @DecimalMin("0.00") BigDecimal monthlyRent, @NotNull @DecimalMin("0.00") BigDecimal dailyRate) {
    }
    public record AssignBedRequest(@NotNull UUID bedId, @NotNull LocalDate startedOn) {
    }
    public record CheckoutRequest(@NotNull LocalDate checkedOutOn) {
    }
    public record AllocationInput(@NotNull UUID rentRecordId,
                                  @NotNull @DecimalMin(value = "0.01") BigDecimal amount) {
    }
    public record PaymentRequest(@NotNull UUID residentId, @NotNull @DecimalMin(value = "0.01") BigDecimal amount,
                                 @NotNull LocalDate paymentDate, @NotBlank String method,
                                 String referenceNumber, String note, List<@Valid AllocationInput> allocations) {
    }
    public record CreditAllocationRequest(@NotNull List<@Valid AllocationInput> allocations) {
    }
    public record DepositRequest(@NotBlank String transactionType, @NotNull @DecimalMin(value = "0.01") BigDecimal amount,
                                 @NotNull LocalDate transactionDate, String reason) {
    }
}