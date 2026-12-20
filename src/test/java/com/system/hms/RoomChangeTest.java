package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Moving a resident from one bed to another. */
class RoomChangeTest extends ApiTestSupport {

    private record Setup(String token, UUID hostel, UUID resident, Map<String, Object> from, Map<String, Object> to) {}

    private Setup setUp() {
        String token = provisionOwner("move-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5000);
        createRoom(token, hostel, "A-1", 2);
        createRoom(token, hostel, "A-2", 2);
        List<Map<String, Object>> all = beds(token, hostel);
        Map<String, Object> from = all.get(0);
        Map<String, Object> to = all.get(2);
        UUID resident = checkIn(token, hostel, "Mover", uniquePhone("98"), from.get("id"), 5000);
        assertThat(resident).as("resident created").isNotNull();
        return new Setup(token, hostel, resident, from, to);
    }

    private Res changeRoom(Setup s, Object bedId) {
        return post("/api/v1/residents/" + s.resident() + "/room-changes", Map.of("bedId", bedId), s.token(), s.hostel());
    }

    private Map<String, Object> bedById(Setup s, Object bedId) {
        return beds(s.token(), s.hostel()).stream()
                .filter(b -> bedId.equals(b.get("id")))
                .findFirst().orElseThrow();
    }

    @Test
    @DisplayName("moving a resident updates the profile and frees the old bed")
    void moveSucceeds() {
        Setup s = setUp();

        Res response = changeRoom(s, s.to().get("id"));
        assertThat(response.status).as("POST room-changes -> %s", response).isEqualTo(200);
        assertThat(response.body.get("roomNumber")).isEqualTo("A-2");

        Map<String, Object> detail = get("/api/v1/residents/" + s.resident(), s.token(), s.hostel()).body;
        assertThat(detail.get("roomNumber")).isEqualTo("A-2");
        assertThat(detail.get("bedLabel")).isEqualTo(s.to().get("bedLabel"));

        assertThat(bedById(s, s.from().get("id")).get("residentId")).as("old bed freed").isNull();
        assertThat(bedById(s, s.to().get("id")).get("residentId")).as("new bed taken").isEqualTo(s.resident().toString());
    }

    @Test
    @DisplayName("the resident keeps exactly one active allocation after a move")
    void moveLeavesOneActiveAllocation() {
        Setup s = setUp();
        changeRoom(s, s.to().get("id"));

        long occupied = beds(s.token(), s.hostel()).stream()
                .filter(b -> s.resident().toString().equals(String.valueOf(b.get("residentId"))))
                .count();
        assertThat(occupied).as("beds held by the resident").isEqualTo(1);
    }

    @Test
    @DisplayName("moving into an occupied bed is refused")
    void occupiedBedRejected() {
        Setup s = setUp();
        UUID other = checkIn(s.token(), s.hostel(), "Sitter", uniquePhone("97"), s.to().get("id"), 5000);
        assertThat(other).isNotNull();

        Res response = changeRoom(s, s.to().get("id"));
        assertThat(response.status).as("move onto an occupied bed").isEqualTo(409);
        assertThat(String.valueOf(response.body.get("message"))).containsIgnoringCase("unavailable");
    }

    @Test
    @DisplayName("moving to the bed they already have is refused")
    void sameBedRejected() {
        Setup s = setUp();
        Res response = changeRoom(s, s.from().get("id"));
        assertThat(response.status).as("move to the current bed").isEqualTo(409);
    }

    @Test
    @DisplayName("another hostel's bed cannot be used as a destination")
    void otherTenantBedRejected() {
        Setup s = setUp();
        String otherToken = provisionOwner("move-b-" + UUID.randomUUID() + "@test.local");
        UUID otherHostel = createHostel(otherToken, 5000);
        createRoom(otherToken, otherHostel, "B-1", 2);
        Object foreignBed = beds(otherToken, otherHostel).get(0).get("id");

        Res response = changeRoom(s, foreignBed);
        assertThat(response.status).as("move to another tenant's bed").isEqualTo(409);
    }

    @Test
    @DisplayName("a resident with no bed cannot be moved")
    void residentWithoutBedRejected() {
        String token = provisionOwner("move-c-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5000);
        createRoom(token, hostel, "C-1", 2);
        List<Map<String, Object>> all = beds(token, hostel);
        UUID resident = checkIn(token, hostel, "Bedless", uniquePhone("96"), null, 5000);
        assertThat(resident).isNotNull();

        Res response = post("/api/v1/residents/" + resident + "/room-changes",
                Map.of("bedId", all.get(0).get("id")), token, hostel);
        assertThat(response.status).as("resident with no current bed").isEqualTo(409);
    }
}
