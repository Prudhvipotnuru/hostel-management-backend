package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Beds cannot be double-booked and rooms cannot shrink below their occupants. */
class BedAllocationTest extends ApiTestSupport {

    @Test
    @DisplayName("checking a second resident into an occupied bed is refused")
    void occupiedBedRejected() {
        String token = provisionOwner("bed-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5000);
        createRoom(token, hostel, "501", 2);
        Object bedId = beds(token, hostel).get(0).get("id");

        assertThat(checkIn(token, hostel, "First", "96" + System.nanoTime() % 1000000000L, bedId, 5000)).isNotNull();

        var second = post("/api/v1/residents", Map.of(
                "fullName", "Second",
                "phoneNumber", "97" + System.nanoTime() % 1000000000L,
                "joinedOn", java.time.LocalDate.now().minusDays(5).toString(),
                "billingMethod", "JOINING_DATE",
                "monthlyRent", 5000,
                "dailyRate", 300,
                "bedId", bedId), token, hostel);

        assertThat(second.is4xx())
                .as("second check-in to the same bed").isTrue();
    }

    @Test
    @DisplayName("a room cannot be shrunk below its occupied beds")
    void shrinkBelowOccupancyRejected() {
        String token = provisionOwner("shrink-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5000);
        UUID room = createRoom(token, hostel, "601", 3);
        var bedRows = beds(token, hostel);
        checkIn(token, hostel, "One", "981" + System.nanoTime() % 100000000L, bedRows.get(0).get("id"), 5000);
        checkIn(token, hostel, "Two", "982" + System.nanoTime() % 100000000L, bedRows.get(1).get("id"), 5000);

        var response = patch("/api/v1/rooms/" + room + "/beds", Map.of("bedCount", 1), token, hostel);
        assertThat(response.is4xx())
                .as("shrinking a room below its two occupants").isTrue();
    }
}
