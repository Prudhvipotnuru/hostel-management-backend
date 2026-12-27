package com.system.hms.api;

import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import com.system.hms.support.HostelAccess;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.system.hms.api.dto.*;

/** Rooms and their beds. */
@RestController
@RequestMapping("/api/v1")
public class RoomController extends ApiSupport {
    private final JdbcTemplate jdbc;
    private final com.system.hms.rent.RentTermsWriter rentTermsWriter;
    private final com.system.hms.rent.RentRecordService rentRecordService;

    public RoomController(JdbcTemplate jdbc, HostelAccess hostelAccess,
                          com.system.hms.rent.RentTermsWriter rentTermsWriter,
                          com.system.hms.rent.RentRecordService rentRecordService) {
        super(hostelAccess);
        this.jdbc = jdbc;
        this.rentTermsWriter = rentTermsWriter;
        this.rentRecordService = rentRecordService;
    }

    @GetMapping("/rooms")
    public Map<String, Object> listRooms(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                         @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "20") int size,
                                         @RequestParam(defaultValue = "false") boolean archived) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        int limit = clampSize(size);
        Long total = jdbc.queryForObject(
                "SELECT count(*) FROM rooms WHERE hostel_id = ? AND (archived_at IS NOT NULL) = ?",
                Long.class, hostelId, archived);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT ro.id, ro.room_number AS "roomNumber", ro.floor_label AS "floorLabel",
                       ro.note, ro.monthly_rent AS "monthlyRent", ro.daily_rate AS "dailyRate",
                       ro.proration_rate AS "prorationRate",
                       count(b.id) AS "bedCount",
                       count(a.id) FILTER (WHERE a.id IS NOT NULL) AS "occupiedBeds",
                       count(b.id) FILTER (WHERE b.status = 'AVAILABLE' AND a.id IS NULL) AS "availableBeds",
                       EXISTS (SELECT 1 FROM bed_allocations a2 JOIN beds b2 ON b2.id = a2.bed_id
                               WHERE b2.room_id = ro.id) AS "hadResidents"
                FROM rooms ro
                LEFT JOIN beds b ON b.room_id = ro.id AND b.status <> 'INACTIVE'
                LEFT JOIN bed_allocations a ON a.bed_id = b.id AND a.ended_on IS NULL
                WHERE ro.hostel_id = ? AND (ro.archived_at IS NOT NULL) = ?
                GROUP BY ro.id ORDER BY ro.room_number
                LIMIT ? OFFSET ?
                """, hostelId, archived, limit, pageOffset(page, limit));
        return pageOf(rows, total == null ? 0 : total, page, limit);
    }

    @GetMapping("/rooms/{roomId}")
    public Map<String, Object> oneRoom(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                       @PathVariable UUID roomId) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT ro.id, ro.room_number AS "roomNumber", ro.floor_label AS "floorLabel",
                       ro.note, ro.monthly_rent AS "monthlyRent", ro.daily_rate AS "dailyRate",
                       ro.proration_rate AS "prorationRate",
                       ro.archived_at IS NOT NULL AS "archived",
                       count(b.id) AS "bedCount",
                       count(a.id) FILTER (WHERE a.id IS NOT NULL) AS "occupiedBeds",
                       count(b.id) FILTER (WHERE b.status = 'AVAILABLE' AND a.id IS NULL) AS "availableBeds",
                       EXISTS (SELECT 1 FROM bed_allocations a2 JOIN beds b2 ON b2.id = a2.bed_id
                               WHERE b2.room_id = ro.id) AS "hadResidents"
                FROM rooms ro
                LEFT JOIN beds b ON b.room_id = ro.id AND b.status <> 'INACTIVE'
                LEFT JOIN bed_allocations a ON a.bed_id = b.id AND a.ended_on IS NULL
                WHERE ro.id = ? AND ro.hostel_id = ?
                GROUP BY ro.id
                """, roomId, hostelId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found");
        return rows.get(0);
    }

    @PostMapping("/rooms")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> createRoom(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                           @Valid @RequestBody CreateRoomRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        UUID roomId = jdbc.queryForObject("""
                INSERT INTO rooms (hostel_id, room_number, floor_label, note, monthly_rent, daily_rate, proration_rate)
                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, request.roomNumber().trim(), request.floorLabel(),
                request.note(), request.monthlyRent(), request.dailyRate(), request.prorationRate());
        for (int number = 1; number <= request.bedCount(); number++) {
            jdbc.update("INSERT INTO beds (hostel_id, room_id, bed_label) VALUES (?, ?, ?)",
                    hostelId, roomId, "Bed " + number);
        }
        return jdbc.queryForMap("""
                SELECT ro.id, ro.room_number AS "roomNumber", ro.floor_label AS "floorLabel",
                       ro.note, ro.monthly_rent AS "monthlyRent", ro.daily_rate AS "dailyRate",
                       ro.proration_rate AS "prorationRate",
                       count(b.id) AS "bedCount", 0 AS "occupiedBeds", count(b.id) AS "availableBeds"
                FROM rooms ro JOIN beds b ON b.room_id = ro.id WHERE ro.id = ?
                GROUP BY ro.id
                """, roomId);
    }

    @PatchMapping("/rooms/{roomId}/restore")
    public Map<String, Object> restoreRoom(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                           @PathVariable UUID roomId) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        int updated = jdbc.update(
                "UPDATE rooms SET archived_at = NULL WHERE id = ? AND hostel_id = ? AND archived_at IS NOT NULL",
                roomId, hostelId);
        if (updated == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Archived room not found");
        return Map.of("roomId", roomId, "restored", true);
    }

    @DeleteMapping("/rooms/{roomId}")
    public Map<String, Object> removeRoom(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                          @PathVariable UUID roomId) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        Integer owned = jdbc.queryForObject(
                "SELECT count(*) FROM rooms WHERE id = ? AND hostel_id = ?", Integer.class, roomId, hostelId);
        if (owned == null || owned == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found");

        // any history - a resident who lived here, even once - means archive, not delete
        Integer history = jdbc.queryForObject("""
                SELECT count(*) FROM bed_allocations a JOIN beds b ON b.id = a.bed_id
                WHERE b.room_id = ? AND b.hostel_id = ?
                """, Integer.class, roomId, hostelId);
        if (history != null && history > 0) {
            jdbc.update("UPDATE rooms SET archived_at = now() WHERE id = ? AND hostel_id = ?", roomId, hostelId);
            return Map.of("roomId", roomId, "archived", true);
        }
        jdbc.update("DELETE FROM beds WHERE room_id = ? AND hostel_id = ?", roomId, hostelId);
        jdbc.update("DELETE FROM rooms WHERE id = ? AND hostel_id = ?", roomId, hostelId);
        return Map.of("roomId", roomId, "deleted", true);
    }

    @PatchMapping("/rooms/{roomId}/note")
    public Map<String, Object> setNote(Authentication auth, @RequestHeader("X-Hostel-Id") String hostelHeader,
                                       @PathVariable UUID roomId,
                                       @Valid @RequestBody RoomNoteRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        int updated = jdbc.update("UPDATE rooms SET note = ?, updated_at = now() WHERE id = ? AND hostel_id = ?",
                request.note() == null ? null : request.note().trim(), roomId, hostelId);
        if (updated == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found");
        return jdbc.queryForMap("SELECT id, room_number AS \"roomNumber\", note FROM rooms WHERE id = ?", roomId);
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
                       ro.room_number AS "roomNumber", ro.note AS "note",
                       ro.monthly_rent AS "monthlyRent",
                       ro.daily_rate AS "dailyRate", r.id AS "residentId", r.full_name AS "residentName"
                FROM beds b JOIN rooms ro ON ro.id = b.room_id
                LEFT JOIN bed_allocations a ON a.bed_id = b.id AND a.ended_on IS NULL
                LEFT JOIN residents r ON r.id = a.resident_id
                WHERE b.hostel_id = ? AND b.status <> 'INACTIVE' AND ro.archived_at IS NULL
                ORDER BY ro.room_number, b.bed_label
                """, hostelId);
    }

    // ---- room rates ---------------------------------------------------------

    @PatchMapping("/rooms/{roomId}/rates")
    @Transactional
    public Map<String, Object> changeRoomRates(Authentication auth,
                                               @RequestHeader("X-Hostel-Id") String hostelHeader,
                                               @PathVariable UUID roomId,
                                               @Valid @RequestBody RoomRatesRequest request) {
        UUID hostelId = ownedHostel(auth, hostelHeader);
        List<Map<String, Object>> updated = jdbc.queryForList("""
                UPDATE rooms SET monthly_rent = ?, daily_rate = ?, updated_at = now()
                WHERE id = ? AND hostel_id = ?
                RETURNING id, room_number AS "roomNumber", monthly_rent AS "monthlyRent",
                          daily_rate AS "dailyRate"
                """, request.monthlyRent(), request.dailyRate(), roomId, hostelId);
        if (updated.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found");
        }

        // The owner asked for the new rent to apply to everyone in this room -
        // the same choice a room move offers: wait for the next cycle, or start
        // today and split the cycle already billed.
        if (Boolean.TRUE.equals(request.applyToResidents())
                && (request.monthlyRent() != null || request.dailyRate() != null)) {
            LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
            boolean split = "SPLIT".equalsIgnoreCase(request.rentChange() == null ? "" : request.rentChange());
            List<Map<String, Object>> residents = jdbc.queryForList("""
                    SELECT r.id, t.id AS terms_id, t.cycle_day, t.billing_method,
                           t.billing_mode, t.monthly_rent, t.daily_rate
                    FROM bed_allocations a
                    JOIN beds b ON b.id = a.bed_id
                    JOIN residents r ON r.id = a.resident_id
                    JOIN resident_rent_terms t ON t.resident_id = r.id AND t.effective_to IS NULL
                    WHERE b.room_id = ? AND b.hostel_id = ? AND a.ended_on IS NULL
                      AND r.status = 'ACTIVE'
                    """, roomId, hostelId);
            for (Map<String, Object> resident : residents) {
                UUID residentId = (UUID) resident.get("id");
                int cycleDay = ((Number) resident.get("cycle_day")).intValue();
                String billingMethod = (String) resident.get("billing_method");
                boolean daily = "DAILY".equals(String.valueOf(resident.get("billing_mode")));

                // a daily stay follows the room's daily rate; a monthly one its monthly rent
                if (daily && request.dailyRate() == null) continue;
                if (!daily && request.monthlyRent() == null) continue;

                BigDecimal monthly = daily
                        ? (resident.get("monthly_rent") == null ? null : new BigDecimal(String.valueOf(resident.get("monthly_rent"))))
                        : request.monthlyRent();
                BigDecimal newRate = daily ? request.dailyRate() : request.prorationRate();
                BigDecimal oldRate = request.oldRates() == null || request.oldRates().get(residentId.toString()) == null
                        ? null
                        : request.oldRates().get(residentId.toString());

                // a daily stay has no cycle boundary - the new rate starts today
                boolean startsToday = split || daily;
                LocalDate from = startsToday ? today : nextCycleBoundary(today, cycleDay);
                UUID termsId = rentTermsWriter.scheduleNewRent(hostelId, residentId, from,
                        monthly, daily ? request.dailyRate() : null,
                        billingMethod, cycleDay, daily ? "DAILY" : "MONTHLY");
                if (startsToday) {
                    rentRecordService.splitCycleAtMove(hostelId, residentId, today, monthly, termsId, newRate, oldRate);
                }
            }
        }
        return updated.get(0);
    }

    private LocalDate nextCycleBoundary(LocalDate from, int cycleDay) {
        LocalDate boundary = cycleDate(YearMonth.from(from), cycleDay);
        return boundary.isAfter(from) ? boundary : cycleDate(YearMonth.from(from).plusMonths(1), cycleDay);
    }

    private LocalDate cycleDate(YearMonth month, int day) {
        return month.atDay(Math.min(day, month.lengthOfMonth()));
    }
}
