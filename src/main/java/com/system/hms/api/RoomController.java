package com.system.hms.api;

import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import com.system.hms.support.HostelAccess;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.system.hms.api.dto.*;

/** Rooms and their beds. */
@RestController
@RequestMapping("/api/v1")
public class RoomController extends ApiSupport {
    private final JdbcTemplate jdbc;

    public RoomController(JdbcTemplate jdbc, HostelAccess hostelAccess) {
        super(hostelAccess);
        this.jdbc = jdbc;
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
                       ro.monthly_rent AS "monthlyRent", ro.daily_rate AS "dailyRate",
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
                INSERT INTO rooms (hostel_id, room_number, floor_label, monthly_rent, daily_rate)
                VALUES (?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, hostelId, request.roomNumber().trim(), request.floorLabel(),
                request.monthlyRent(), request.dailyRate());
        for (int number = 1; number <= request.bedCount(); number++) {
            jdbc.update("INSERT INTO beds (hostel_id, room_id, bed_label) VALUES (?, ?, ?)",
                    hostelId, roomId, "Bed " + number);
        }
        return jdbc.queryForMap("""
                SELECT ro.id, ro.room_number AS "roomNumber", ro.floor_label AS "floorLabel",
                       ro.monthly_rent AS "monthlyRent", ro.daily_rate AS "dailyRate",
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
        return updated.get(0);
    }
}
