package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** A room name, its tag and its floor are shown beside each other: they are short. */
class RoomFieldLimitsTest extends ApiTestSupport {

    @Test
    @DisplayName("a room number longer than 10 characters is refused")
    void roomNumberTooLong() {
        String token = provisionOwner("lim1-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 6000);

        Res tooLong = post("/api/v1/rooms", Map.of("roomNumber", "12345678901", "bedCount", 1), token, hostel);
        assertThat(tooLong.status).isEqualTo(400);
        assertThat(String.valueOf(tooLong.body)).contains("VALIDATION_ERROR");

        Res atLimit = post("/api/v1/rooms", Map.of("roomNumber", "1234567890", "bedCount", 1), token, hostel);
        assertThat(atLimit.status).as("10 characters is allowed: %s", atLimit.body).isEqualTo(201);
    }

    @Test
    @DisplayName("a tag or a floor longer than 20 characters is refused")
    void noteAndFloorTooLong() {
        String token = provisionOwner("lim2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 6000);

        Res longNote = post("/api/v1/rooms", Map.of("roomNumber", "N-1", "bedCount", 1,
                "note", "123456789012345678901"), token, hostel);
        assertThat(longNote.status).isEqualTo(400);

        Res longFloor = post("/api/v1/rooms", Map.of("roomNumber", "N-2", "bedCount", 1,
                "floorLabel", "123456789012345678901"), token, hostel);
        assertThat(longFloor.status).isEqualTo(400);

        Res ok = post("/api/v1/rooms", Map.of("roomNumber", "N-3", "bedCount", 1,
                "note", "12345678901234567890", "floorLabel", "12345678901234567890"), token, hostel);
        assertThat(ok.status).as("20 characters each is allowed: %s", ok.body).isEqualTo(201);
    }

    @Test
    @DisplayName("changing the tag to more than 20 characters is refused")
    void noteUpdateTooLong() {
        String token = provisionOwner("lim3-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 6000);
        Res created = post("/api/v1/rooms", Map.of("roomNumber", "T-1", "bedCount", 1, "note", "AC"), token, hostel);
        UUID roomId = UUID.fromString(String.valueOf(created.body.get("id")));

        Res tooLong = patch("/api/v1/rooms/" + roomId + "/note",
                Map.of("note", "123456789012345678901"), token, hostel);
        assertThat(tooLong.status).isEqualTo(400);

        Res ok = patch("/api/v1/rooms/" + roomId + "/note",
                Map.of("note", "12345678901234567890"), token, hostel);
        assertThat(ok.status).isEqualTo(200);
        assertThat(ok.body.get("note")).isEqualTo("12345678901234567890");
    }

    @Test
    @DisplayName("the beds list and the resident carry the room's tag")
    void noteReachesTheLists() {
        String token = provisionOwner("lim4-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 6000);
        Res created = post("/api/v1/rooms", Map.of("roomNumber", "T-2", "bedCount", 1, "note", "AC",
                "monthlyRent", 6000), token, hostel);
        UUID roomId = UUID.fromString(String.valueOf(created.body.get("id")));
        UUID bed = beds(token, hostel).stream()
                .filter(b -> roomId.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        assertThat(beds(token, hostel)).anySatisfy(b -> {
            assertThat(b.get("note")).isEqualTo("AC");
            assertThat(b.get("monthlyRent")).isNotNull();
        });

        Res resident = post("/api/v1/residents", Map.of("fullName", "Tagged", "phoneNumber", uniquePhone("95"),
                "joinedOn", java.time.LocalDate.now().toString(), "billingMethod", "JOINING_DATE",
                "monthlyRent", 6000, "bedId", bed.toString()), token, hostel);
        assertThat(resident.status).isEqualTo(201);
        Map<String, Object> detail = get("/api/v1/residents/" + resident.body.get("id"), token, hostel).body;
        assertThat(detail.get("roomNote")).isEqualTo("AC");
    }
}
