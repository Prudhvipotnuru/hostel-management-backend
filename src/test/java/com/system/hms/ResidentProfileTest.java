package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The resident profile screen and its edit rules. */
class ResidentProfileTest extends ApiTestSupport {

    private record Fixture(String token, UUID hostel, UUID resident) {}

    private Fixture setUp() {
        String token = provisionOwner("profile-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 6000);
        createRoom(token, hostel, "401", 2);
        Object bedId = beds(token, hostel).get(0).get("id");
        UUID resident = checkIn(token, hostel, "Sita Devi",
                "94" + System.nanoTime() % 1000000000L, bedId, 6000);
        return new Fixture(token, hostel, resident);
    }

    @Test
    @DisplayName("profile returns contact, stay, money and history in one call")
    void detailHasEverySection() {
        Fixture f = setUp();
        Res response = get("/api/v1/residents/" + f.resident(), f.token(), f.hostel());
        assertThat(response.status).as("GET /residents/%s -> %s", f.resident(), response).isEqualTo(200);
        Map<String, Object> detail = response.body;

        assertThat(detail).containsKeys(
                "fullName", "phoneNumber", "status", "joinedOn",
                "roomNumber", "bedLabel", "stayDays",
                "monthlyRent", "amountDue", "totalRent", "totalPaid", "rentCredit",
                "depositBalance", "paymentCount", "nextDueDate");
        assertThat(detail.get("fullName")).isEqualTo("Sita Devi");
        assertThat(String.valueOf(detail.get("roomNumber"))).isEqualTo("401");
        assertThat(detail.get("status")).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("name and email can be updated")
    void profileUpdatePersists() {
        Fixture f = setUp();
        var response = patch("/api/v1/residents/" + f.resident(),
                Map.of("fullName", "Sita Devi Updated", "email", "sita@example.com"),
                f.token(), f.hostel());
        assertThat(response.status).as("PATCH /residents/%s -> %s", f.resident(), response).isEqualTo(200);

        Res after = get("/api/v1/residents/" + f.resident(), f.token(), f.hostel());
        assertThat(after.status).as("GET /residents/%s -> %s", f.resident(), after).isEqualTo(200);
        Map<String, Object> detail = after.body;
        assertThat(detail.get("fullName")).isEqualTo("Sita Devi Updated");
        assertThat(detail.get("email")).isEqualTo("sita@example.com");
    }

    @Test
    @DisplayName("blank name is rejected, unknown resident is 404")
    void invalidUpdatesRejected() {
        Fixture f = setUp();
        assertThat(patch("/api/v1/residents/" + f.resident(),
                Map.of("fullName", "   "), f.token(), f.hostel()).status)
                .as("blank name").isEqualTo(400);

        assertThat(get("/api/v1/residents/00000000-0000-0000-0000-000000000000",
                f.token(), f.hostel()).status)
                .as("unknown resident").isEqualTo(404);
    }

    @Test
    @DisplayName("a phone already used in the hostel is rejected")
    void duplicatePhoneRejected() {
        Fixture f = setUp();
        String takenPhone = String.valueOf(
                get("/api/v1/residents/" + f.resident(), f.token(), f.hostel()).body.get("phoneNumber"));

        createRoom(f.token(), f.hostel(), "402", 2);
        var freeBeds = beds(f.token(), f.hostel()).stream()
                .filter(b -> b.get("residentId") == null && "AVAILABLE".equals(b.get("status"))).toList();
        UUID second = checkIn(f.token(), f.hostel(), "Other Person",
                "95" + System.nanoTime() % 1000000000L, freeBeds.get(0).get("id"), 6000);
        assertThat(second).isNotNull();

        assertThat(patch("/api/v1/residents/" + second,
                Map.of("phoneNumber", takenPhone), f.token(), f.hostel()).status)
                .as("duplicate phone").isEqualTo(409);
    }
}
