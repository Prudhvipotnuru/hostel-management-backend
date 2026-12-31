package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** What the residents list shows: dues on the row, the status tabs, a search that finds a room. */
class ResidentsListTest extends ApiTestSupport {

    private record Fixture(String token, UUID hostel, UUID roomA, UUID roomB, UUID owes, UUID settled) {}

    private Fixture setUp() {
        String token = provisionOwner("list-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 6000);
        UUID roomA = createRoom(token, hostel, "204", 2);
        UUID roomB = createRoom(token, hostel, "301", 2);
        UUID bedA = beds(token, hostel).stream()
                .filter(b -> roomA.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        UUID bedB = beds(token, hostel).stream()
                .filter(b -> roomB.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        UUID owes = checkIn(token, hostel, "Ravi Kumar", "91" + System.nanoTime() % 1000000000L, bedA, 6000);
        UUID settled = checkIn(token, hostel, "Meena Rao", "92" + System.nanoTime() % 1000000000L, bedB, 6000);
        recordPayment(token, hostel, settled, 6000);
        return new Fixture(token, hostel, roomA, roomB, owes, settled);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> content(String token, UUID hostel, String query) {
        Res res = get("/api/v1/residents" + query, token, hostel);
        assertThat(res.status).as("GET /residents%s -> %s", query, res.body).isEqualTo(200);
        return (List<Map<String, Object>>) res.body.get("content");
    }

    private Map<String, Object> row(List<Map<String, Object>> rows, String name) {
        return rows.stream().filter(r -> name.equals(String.valueOf(r.get("fullName")))).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("each row says who owes and who has credit")
    void duesOnTheRow() {
        Fixture f = setUp();
        List<Map<String, Object>> rows = content(f.token(), f.hostel(), "");

        assertThat(Double.parseDouble(String.valueOf(row(rows, "Ravi Kumar").get("amountDue"))))
                .as("never paid: the whole bill is due").isGreaterThan(0);
        assertThat(Double.parseDouble(String.valueOf(row(rows, "Meena Rao").get("amountDue"))))
                .as("paid in full").isZero();
    }

    @Test
    @DisplayName("the status tabs filter, and carry their counts")
    void statusFilter() {
        Fixture f = setUp();
        post("/api/v1/residents/" + f.settled() + "/checkouts", Map.of("checkedOutOn", java.time.LocalDate.now().toString()),
                f.token(), f.hostel());

        Res active = get("/api/v1/residents?status=ACTIVE", f.token(), f.hostel());
        assertThat(content(f.token(), f.hostel(), "?status=ACTIVE")).extracting(r -> r.get("fullName"))
                .containsExactly("Ravi Kumar");

        @SuppressWarnings("unchecked")
        Map<String, Object> counts = (Map<String, Object>) active.body.get("statusCounts");
        assertThat(((Number) counts.get("ACTIVE")).longValue()).isEqualTo(1);
        assertThat(((Number) counts.get("CHECKED_OUT")).longValue()).isEqualTo(1);
        assertThat(((Number) counts.get("ALL")).longValue()).isEqualTo(2);
    }

    @Test
    @DisplayName("the tab and the search work together, and the tab is not case sensitive")
    void tabAndSearchTogether() {
        Fixture f = setUp();
        post("/api/v1/residents/" + f.settled() + "/checkouts",
                Map.of("checkedOutOn", java.time.LocalDate.now().toString()), f.token(), f.hostel());

        List<Map<String, Object>> active = content(f.token(), f.hostel(), "?status=active");
        assertThat(active).extracting(r -> r.get("fullName")).containsExactly("Ravi Kumar");

        List<Map<String, Object>> byRoom = content(f.token(), f.hostel(), "?status=ACTIVE&search=204");
        assertThat(byRoom).extracting(r -> r.get("fullName")).containsExactly("Ravi Kumar");

        List<Map<String, Object>> none = content(f.token(), f.hostel(), "?status=CHECKED_OUT&search=204");
        assertThat(none).as("204 holds an active resident, not a checked-out one").isEmpty();
    }

    @Test
    @DisplayName("typing a room number finds the people in that room")
    void searchByRoom() {
        Fixture f = setUp();
        List<Map<String, Object>> rows = content(f.token(), f.hostel(), "?search=204");
        assertThat(rows).extracting(r -> r.get("fullName")).containsExactly("Ravi Kumar");

        List<Map<String, Object>> byName = content(f.token(), f.hostel(), "?search=meena");
        assertThat(byName).extracting(r -> r.get("fullName")).containsExactly("Meena Rao");
    }
}
