package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every route that takes an id, called by an owner who does not own it.
 *
 * <p>TenantIsolationTest covers a handful; a single missed route leaks another
 * owner's residents, and it is cheap to walk the whole list.
 */
class TenantIsolationSweepTest extends ApiTestSupport {

    @Test
    @DisplayName("no id-bearing route serves another hostel's data")
    void sweep() {
        // owner A with a resident and a room
        String a = provisionOwner("sweep-a-" + UUID.randomUUID() + "@test.local");
        UUID hostelA = createHostel(a, 5500);
        UUID roomA = createRoom(a, hostelA, "A-1", 2);
        UUID residentA = checkIn(a, hostelA, "Private Person", uniquePhone("80"), null, 5500);
        post("/api/v1/payments", Map.of("residentId", residentA.toString(), "amount", 100,
                "paymentDate", LocalDate.now().toString(), "method", "UPI"), a, hostelA);

        // owner B, pointing at A's ids while claiming B's hostel
        String b = provisionOwner("sweep-b-" + UUID.randomUUID() + "@test.local");
        UUID hostelB = createHostel(b, 5500);

        List<String> leaks = new java.util.ArrayList<>();

        // reads
        for (String path : List.of(
                "/api/v1/residents/" + residentA,
                "/api/v1/residents/" + residentA + "/deposit-transactions")) {
            Res res = get(path, b, hostelB);
            if (res.status < 400) leaks.add("GET " + path + " -> " + res.status);
        }

        // writes
        Map<String, Object> residentPatch = new HashMap<>();
        residentPatch.put("fullName", "Hacked");
        Map<String, Object> rentTerms = new HashMap<>();
        rentTerms.put("billingMethod", "FIRST_OF_MONTH");
        rentTerms.put("monthlyRent", 1);
        rentTerms.put("dailyRate", 1);

        record Attempt(String label, Res res) {}
        List<Attempt> attempts = List.of(
                new Attempt("PATCH /residents/{id}", patch("/api/v1/residents/" + residentA, residentPatch, b, hostelB)),
                new Attempt("PATCH /residents/{id}/rent-terms", patch("/api/v1/residents/" + residentA + "/rent-terms", rentTerms, b, hostelB)),
                new Attempt("POST /residents/{id}/checkouts", post("/api/v1/residents/" + residentA + "/checkouts", Map.of("checkedOutOn", LocalDate.now().toString()), b, hostelB)),
                new Attempt("POST /residents/{id}/bed-allocations", post("/api/v1/residents/" + residentA + "/bed-allocations", Map.of("bedId", UUID.randomUUID().toString(), "effectiveFrom", LocalDate.now().toString()), b, hostelB)),
                new Attempt("POST /residents/{id}/room-changes", post("/api/v1/residents/" + residentA + "/room-changes", Map.of("roomId", roomA.toString()), b, hostelB)),
                new Attempt("POST /residents/{id}/deposit-transactions", post("/api/v1/residents/" + residentA + "/deposit-transactions", Map.of("transactionType", "COLLECTION", "amount", 100, "transactionDate", LocalDate.now().toString()), b, hostelB)),
                new Attempt("POST /residents/{id}/rent-terms/preview", post("/api/v1/residents/" + residentA + "/rent-terms/preview", rentTerms, b, hostelB)),
                new Attempt("PATCH /rooms/{id}/beds", patch("/api/v1/rooms/" + roomA + "/beds", Map.of("bedCount", 5), b, hostelB)),
                new Attempt("PATCH /rooms/{id}/rates", patch("/api/v1/rooms/" + roomA + "/rates", Map.of("monthlyRent", 1), b, hostelB)),
                new Attempt("POST /payments (foreign resident)", post("/api/v1/payments", Map.of("residentId", residentA.toString(), "amount", 100, "paymentDate", LocalDate.now().toString(), "method", "UPI"), b, hostelB))
        );
        for (Attempt attempt : attempts) {
            if (attempt.res().status < 400) {
                leaks.add(attempt.label() + " -> " + attempt.res().status);
            }
        }

        assertThat(leaks).as("routes that let another owner through").isEmpty();

        // and A's data is untouched
        Res after = get("/api/v1/residents/" + residentA, a, hostelA);
        assertThat(after.status).isEqualTo(200);
        assertThat(after.body.toString()).contains("Private Person");
    }
}
