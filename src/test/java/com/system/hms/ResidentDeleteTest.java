package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** A resident created by mistake can be removed - but never once money is on record. */
class ResidentDeleteTest extends ApiTestSupport {

    @Test
    @DisplayName("a resident with nothing on record is deleted, and his bed is free again")
    void deleteEmpty() {
        String token = provisionOwner("rdel-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "R-1", 1);
        UUID bed = beds(token, hostel).stream()
                .filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        UUID resident = checkIn(token, hostel, "Typo", uniquePhone("41"), bed, 5500);

        Res res = send("DELETE", "/api/v1/residents/" + resident, null, token, hostel, null, null);
        assertThat(res.status).as("body: %s", res.body).isIn(200, 204);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list =
                (List<Map<String, Object>>) get("/api/v1/residents", token, hostel).body.get("content");
        assertThat(list).noneMatch(r -> resident.toString().equals(String.valueOf(r.get("id"))));
        assertThat(beds(token, hostel)).as("bed is free again")
                .allMatch(b -> b.get("residentId") == null);
    }

    @Test
    @DisplayName("a resident with a payment cannot be deleted")
    void refusesWhenPaid() {
        String token = provisionOwner("rdel2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID resident = checkIn(token, hostel, "Payer", uniquePhone("42"), null, 5500);

        Map<String, Object> pay = new HashMap<>();
        pay.put("residentId", resident.toString());
        pay.put("amount", 1000);
        pay.put("paymentDate", java.time.LocalDate.now().toString());
        pay.put("method", "CASH");
        Res paid = post("/api/v1/payments", pay, token, hostel);
        assertThat(paid.status).as("payment: %s", paid.body).isEqualTo(201);

        Res res = send("DELETE", "/api/v1/residents/" + resident, null, token, hostel, null, null);
        assertThat(res.status).as("refused").isEqualTo(409);
        assertThat(String.valueOf(res.body)).contains("check him out");
    }

    @Test
    @DisplayName("another owner cannot delete him")
    void otherOwner() {
        String token = provisionOwner("rdel3-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID resident = checkIn(token, hostel, "Mine", uniquePhone("43"), null, 5500);
        String other = provisionOwner("rdel4-" + UUID.randomUUID() + "@test.local");
        UUID otherHostel = createHostel(other, 5500);

        Res res = send("DELETE", "/api/v1/residents/" + resident, null, other, otherHostel, null, null);
        assertThat(res.status).isIn(403, 404);
    }
}
