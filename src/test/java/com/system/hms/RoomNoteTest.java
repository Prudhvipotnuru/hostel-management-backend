package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The room note is an identifier: stored, listed, and changeable. */
class RoomNoteTest extends ApiTestSupport {

    @Test
    @DisplayName("a note is saved with the room and comes back in the list")
    void noteRoundTrip() {
        String token = provisionOwner("note-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);

        Res created = post("/api/v1/rooms", Map.of("roomNumber", "201", "floorLabel", "2",
                "note", "AC", "bedCount", 2, "monthlyRent", 6000, "dailyRate", 300), token, hostel);
        assertThat(created.status).as("body: %s", created.body).isEqualTo(201);
        assertThat(created.body.get("note")).isEqualTo("AC");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rooms =
                (List<Map<String, Object>>) get("/api/v1/rooms", token, hostel).body.get("content");
        assertThat(rooms).anySatisfy(room -> assertThat(room.get("note")).isEqualTo("AC"));
    }

    @Test
    @DisplayName("the note can be changed and cleared")
    void noteCanChange() {
        String token = provisionOwner("note2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        Res created = post("/api/v1/rooms", Map.of("roomNumber", "202", "note", "AC",
                "bedCount", 1, "monthlyRent", 6000, "dailyRate", 300), token, hostel);
        UUID roomId = UUID.fromString(created.body.get("id").toString());

        Res changed = patch("/api/v1/rooms/" + roomId + "/note", Map.of("note", "Non-AC"), token, hostel);
        assertThat(changed.status).isEqualTo(200);
        assertThat(changed.body.get("note")).isEqualTo("Non-AC");

        Res cleared = patch("/api/v1/rooms/" + roomId + "/note", Map.of("note", ""), token, hostel);
        assertThat(cleared.status).isEqualTo(200);
    }
}
