package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Changing a room's rent can be applied to the residents in it - from the next cycle. */
class RoomRateApplyTest extends ApiTestSupport {

    private Map<String, Object> rates(Object monthly, boolean apply) {
        Map<String, Object> body = new HashMap<>();
        body.put("monthlyRent", monthly);
        body.put("dailyRate", 300);
        body.put("applyToResidents", apply);
        return body;
    }

    @Test
    @DisplayName("with applyToResidents the resident's rent moves to the room's new rate")
    void applies() {
        String token = provisionOwner("apply-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "R-1", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bed = UUID.fromString(beds.stream()
                .filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .findFirst().orElseThrow().get("id").toString());
        UUID resident = checkIn(token, hostel, "Resident A", uniquePhone("11"), bed, 5000);

        Res res = patch("/api/v1/rooms/" + room + "/rates", rates(7000, true), token, hostel);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(200);

        Res profile = get("/api/v1/residents/" + resident, token, hostel);
        assertThat(new BigDecimal(profile.body.get("monthlyRent").toString()))
                .as("new rent applied").isEqualByComparingTo("7000");
    }

    @Test
    @DisplayName("without it the resident keeps his own rent")
    void doesNotApply() {
        String token = provisionOwner("apply2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "R-2", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bed = UUID.fromString(beds.stream()
                .filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .findFirst().orElseThrow().get("id").toString());
        UUID resident = checkIn(token, hostel, "Resident B", uniquePhone("12"), bed, 5000);

        patch("/api/v1/rooms/" + room + "/rates", rates(7000, false), token, hostel);

        Res profile = get("/api/v1/residents/" + resident, token, hostel);
        assertThat(new BigDecimal(profile.body.get("monthlyRent").toString()))
                .as("resident keeps his terms").isEqualByComparingTo("5000");
    }
}
