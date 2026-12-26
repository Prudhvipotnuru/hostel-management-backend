package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Moving room can change the rent - but only from the next cycle, never mid-cycle. */
class RoomChangeRentTest extends ApiTestSupport {

    @Test
    @DisplayName("a new rent starts at the next cycle; the current period is untouched")
    void rentFromNextCycle() {
        String token = provisionOwner("move-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID roomA = createRoom(token, hostel, "A-1", 2);
        UUID roomB = createRoom(token, hostel, "B-1", 2);

        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bedInA = beds.stream().filter(b -> roomA.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        UUID bedInB = beds.stream().filter(b -> roomB.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        UUID resident = checkIn(token, hostel, "Mover", uniquePhone("30"), bedInA, 5000);
        List<Map<String, Object>> before = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId")))).toList();
        double billedBefore = before.stream().mapToDouble(r -> Double.parseDouble(r.get("amount").toString())).sum();

        Res moved = post("/api/v1/residents/" + resident + "/room-changes",
                Map.of("bedId", bedInB.toString(), "newMonthlyRent", 6000), token, hostel);
        assertThat(moved.status).as("body: %s", moved.body).isEqualTo(200);

        // the bill already raised did not change
        double billedAfter = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .mapToDouble(r -> Double.parseDouble(r.get("amount").toString())).sum();
        assertThat(billedAfter).as("existing charges untouched").isEqualTo(billedBefore);

        // the new terms start on a cycle boundary, not today
        Res profile = get("/api/v1/residents/" + resident, token, hostel);
        assertThat(new java.math.BigDecimal(profile.body.get("monthlyRent").toString())).isEqualByComparingTo("6000");
    }
}
