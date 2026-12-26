package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** An empty room is deleted; one with history is archived so the ledger survives. */
class RoomDeleteTest extends ApiTestSupport {

    @Test
    @DisplayName("a room nobody lived in is deleted")
    void deleteEmpty() {
        String token = provisionOwner("del-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "D-1", 2);

        Res res = send("DELETE", "/api/v1/rooms/" + room, null, token, hostel, null, null);
        assertThat(res.status).as("body: %s", res.body).isIn(200, 204);
        assertThat(res.body.get("deleted")).isEqualTo(true);

        List<Map<String, Object>> rooms = (List<Map<String, Object>>) get("/api/v1/rooms", token, hostel).body.get("content");
        assertThat(rooms).noneMatch(r -> room.toString().equals(String.valueOf(r.get("id"))));
    }

    @Test
    @DisplayName("an archived room leaves the bed list and comes back when restored")
    void archiveThenRestore() {
        String token = provisionOwner("del3-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "D-3", 1);
        List<Map<String, Object>> bedsBefore = beds(token, hostel);
        UUID bed = bedsBefore.stream().filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        checkIn(token, hostel, "Sitter", uniquePhone("21"), bed, 5500);

        send("DELETE", "/api/v1/rooms/" + room, null, token, hostel, null, null);

        assertThat(beds(token, hostel)).as("archived room hidden from the bed list")
                .noneMatch(b -> room.toString().equals(String.valueOf(b.get("roomId"))));

        Res restored = patch("/api/v1/rooms/" + room + "/restore", Map.of(), token, hostel);
        assertThat(restored.status).as("body: %s", restored.body).isEqualTo(200);
        assertThat(beds(token, hostel)).as("back after restore")
                .anyMatch(b -> room.toString().equals(String.valueOf(b.get("roomId"))));
    }

    @Test
    @DisplayName("a room with residents is archived, not deleted")
    void archiveUsed() {
        String token = provisionOwner("del2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "D-2", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bed = beds.stream().filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        checkIn(token, hostel, "Stayer", uniquePhone("20"), bed, 5500);

        Res res = send("DELETE", "/api/v1/rooms/" + room, null, token, hostel, null, null);
        assertThat(res.status).as("body: %s", res.body).isIn(200, 204);
        assertThat(res.body.get("archived")).isEqualTo(true);
    }
}
