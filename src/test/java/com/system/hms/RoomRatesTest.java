package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** A room can carry its own rent instead of inheriting the hostel default. */
class RoomRatesTest extends ApiTestSupport {

    private record Setup(String token, UUID hostel) {}

    private Setup setUp() {
        String token = provisionOwner("rates-" + UUID.randomUUID() + "@test.local");
        return new Setup(token, createHostel(token, 5000));
    }

    private Map<String, Object> roomByName(Setup s, String number) {
        List<Map<String, Object>> rows = (List<Map<String, Object>>) get("/api/v1/rooms?size=50", s.token(), s.hostel()).body.get("content");
        return rows.stream().filter(r -> number.equals(r.get("roomNumber"))).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("a room can be created with its own monthly rent and daily rate")
    void createRoomWithRates() {
        Setup s = setUp();
        Res created = post("/api/v1/rooms", Map.of(
                "roomNumber", "S-1", "floorLabel", "1", "bedCount", 3,
                "monthlyRent", 6500, "dailyRate", 350), s.token(), s.hostel());
        assertThat(created.status).as("create room -> %s", created).isEqualTo(201);

        Map<String, Object> room = roomByName(s, "S-1");
        assertThat(String.valueOf(room.get("monthlyRent"))).startsWith("6500");
        assertThat(String.valueOf(room.get("dailyRate"))).startsWith("350");
    }

    @Test
    @DisplayName("a room created without rates inherits nothing, leaving it null")
    void createRoomWithoutRates() {
        Setup s = setUp();
        createRoom(s.token(), s.hostel(), "S-2", 2);
        Map<String, Object> room = roomByName(s, "S-2");
        assertThat(room.get("monthlyRent")).isNull();
        assertThat(room.get("dailyRate")).isNull();
    }

    @Test
    @DisplayName("rates can be set and then cleared again")
    void updateAndClearRates() {
        Setup s = setUp();
        UUID roomId = createRoom(s.token(), s.hostel(), "S-3", 2);

        Res set = patch("/api/v1/rooms/" + roomId + "/rates",
                Map.of("monthlyRent", 5500, "dailyRate", 300), s.token(), s.hostel());
        assertThat(set.status).as("set rates -> %s", set).isEqualTo(200);
        assertThat(String.valueOf(roomByName(s, "S-3").get("monthlyRent"))).startsWith("5500");

        Map<String, Object> clearBody = new java.util.HashMap<>();
        clearBody.put("monthlyRent", null);
        clearBody.put("dailyRate", null);
        Res cleared = patch("/api/v1/rooms/" + roomId + "/rates", clearBody, s.token(), s.hostel());
        assertThat(cleared.status).as("clear rates -> %s", cleared).isEqualTo(200);
        assertThat(roomByName(s, "S-3").get("monthlyRent")).isNull();
    }

    @Test
    @DisplayName("a negative rate is rejected")
    void negativeRateRejected() {
        Setup s = setUp();
        UUID roomId = createRoom(s.token(), s.hostel(), "S-4", 2);
        Res response = patch("/api/v1/rooms/" + roomId + "/rates",
                Map.of("monthlyRent", -100), s.token(), s.hostel());
        assertThat(response.status).as("negative rent").isEqualTo(400);
    }

    @Test
    @DisplayName("another hostel's room cannot be re-priced")
    void otherTenantRoomRejected() {
        Setup s = setUp();
        String otherToken = provisionOwner("rates-b-" + UUID.randomUUID() + "@test.local");
        UUID otherHostel = createHostel(otherToken, 5000);
        UUID otherRoom = createRoom(otherToken, otherHostel, "X-1", 2);

        Res response = patch("/api/v1/rooms/" + otherRoom + "/rates",
                Map.of("monthlyRent", 1000), s.token(), s.hostel());
        assertThat(response.status).as("foreign room").isEqualTo(404);
    }
}
