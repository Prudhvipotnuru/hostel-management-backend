package com.system.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Joining on the awkward days, through the API rather than the maths.
 *
 * <p>The matrix proves the arithmetic; this proves the door accepts the date and
 * produces a sane first period - February clamped, the cycle day kept, nothing
 * charged before the join.
 */
class BillingEdgeTest extends ApiTestSupport {

    private String token;
    private UUID hostelId;

    @BeforeEach
    void setUp() {
        token = provisionOwner("billing-" + UUID.randomUUID() + "@test.local");
        hostelId = createHostel(token, 5500);
    }

    private UUID join(String joinedOn, String method, Integer cycleDay) {
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Edge " + joinedOn);
        body.put("phoneNumber", uniquePhone("81"));
        body.put("joinedOn", joinedOn);
        body.put("billingMethod", method);
        if (cycleDay != null) body.put("cycleDay", cycleDay);
        body.put("monthlyRent", 5500);
        body.put("dailyRate", 300);
        Res res = post("/api/v1/residents", body, token, hostelId);
        assertThat(res.status).as("join %s %s -> %s", joinedOn, method, res.body).isEqualTo(201);
        return UUID.fromString(res.body.get("id").toString());
    }

    private List<Map<String, Object>> records(UUID residentId) {
        return getList("/api/v1/rent-records", token, hostelId).stream()
                .filter(r -> residentId.toString().equals(String.valueOf(r.get("residentId"))))
                .toList();
    }

    @ParameterizedTest(name = "joining on day {0} with cycle {1}")
    @CsvSource({"29, 29", "30, 30", "31, 31", "31, 1", "31, 15"})
    @DisplayName("a month-end join always produces a period that ends after it starts")
    void monthEndJoin(int joinDay, int cycleDay) {
        LocalDate joined = LocalDate.of(2025, 1, joinDay);
        UUID id = join(joined.toString(), cycleDay == 1 ? "FIRST_OF_MONTH" : "CUSTOM_DAY", cycleDay == 1 ? null : cycleDay);

        List<Map<String, Object>> rows = records(id);
        assertThat(rows).as("charges raised at check-in").isNotEmpty();
        for (Map<String, Object> row : rows) {
            LocalDate start = LocalDate.parse(String.valueOf(row.get("periodStart")).substring(0, 10));
            LocalDate end = LocalDate.parse(String.valueOf(row.get("periodEnd")).substring(0, 10));
            assertThat(end).as("period end after start for %s", row.get("recordType")).isAfter(start);
            assertThat(start).as("nothing charged before the join date").isAfterOrEqualTo(joined);
        }
        Map<String, Object> balance = balanceOf(token, hostelId, id);
        assertThat(Double.parseDouble(balance.get("amountDue").toString())).isGreaterThan(0);
    }

    @Test
    @DisplayName("a rent-terms change that only names the monthly rent still saves")
    void termsWithoutDailyRate() {
        UUID id = join("2025-01-10", "CUSTOM_DAY", 5);

        Map<String, Object> change = new HashMap<>();
        change.put("billingMethod", "CUSTOM_DAY");
        change.put("cycleDay", 5);
        change.put("monthlyRent", 7200);
        Res res = patch("/api/v1/residents/" + id + "/rent-terms", change, token, hostelId);
        assertThat(res.status).as("no dailyRate sent: %s", res.body).isEqualTo(200);

        Map<String, Object> profile = get("/api/v1/residents/" + id, token, hostelId).body;
        assertThat(Double.parseDouble(profile.get("dailyRate").toString()))
                .as("the per-day rate is derived: monthly / 30").isEqualTo(240.0);
    }

    @DisplayName("changing the cycle day mid-month keeps the ledger contiguous")
    @ParameterizedTest(name = "cycle {0} -> {1}")
    @CsvSource({"5, 20", "20, 5", "31, 15"})
    void changeCycleDay(int from, int to) {
        UUID id = join("2025-01-10", "CUSTOM_DAY", from);

        Map<String, Object> change = new HashMap<>();
        change.put("billingMethod", "CUSTOM_DAY");
        change.put("cycleDay", to);
        change.put("monthlyRent", 5500);
        change.put("dailyRate", 300);
        Res res = patch("/api/v1/residents/" + id + "/rent-terms", change, token, hostelId);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(200);

        List<Map<String, Object>> rows = records(id).stream()
                .sorted(java.util.Comparator.comparing(r -> String.valueOf(r.get("periodStart"))))
                .toList();
        for (int i = 1; i < rows.size(); i++) {
            LocalDate prevEnd = LocalDate.parse(String.valueOf(rows.get(i - 1).get("periodEnd")).substring(0, 10));
            LocalDate start = LocalDate.parse(String.valueOf(rows.get(i).get("periodStart")).substring(0, 10));
            assertThat(start).as("row %d starts where the previous ended", i).isEqualTo(prevEnd);
        }
    }
}
