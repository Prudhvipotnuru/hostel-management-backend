package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the first bill costs when a resident joins mid-cycle: monthly / 30 per
 * day, and the owner's typed rate wins for that bill only.
 */
class CheckInProrationTest extends ApiTestSupport {

    private UUID join(String token, UUID hostel, String joinedOn, double monthlyRent, Object dailyRate) {
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Proration " + joinedOn);
        body.put("phoneNumber", uniquePhone("40"));
        body.put("joinedOn", joinedOn);
        body.put("billingMethod", "FIRST_OF_MONTH");
        body.put("monthlyRent", monthlyRent);
        body.put("dailyRate", dailyRate);
        Res res = post("/api/v1/residents", body, token, hostel);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(201);
        return UUID.fromString(res.body.get("id").toString());
    }

    private Map<String, Object> proration(String token, UUID hostel, UUID resident) {
        return getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> "PRORATION".equals(String.valueOf(r.get("recordType"))))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no proration record"));
    }

    @Test
    @DisplayName("7 days of a 6,000 month is 1,400 - monthly / 30, not the old flat rate")
    void derivedFromMonthly() {
        String token = provisionOwner("pro-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID resident = join(token, hostel, "2025-12-25", 6000, null);

        Map<String, Object> row = proration(token, hostel, resident);
        assertThat(String.valueOf(row.get("periodStart"))).startsWith("2025-12-25");
        assertThat(String.valueOf(row.get("periodEnd"))).startsWith("2026-01-01");
        assertThat(new java.math.BigDecimal(row.get("amount").toString()))
                .as("7 days at 6,000 / 30").isEqualByComparingTo("1400.00");
    }

    @Test
    @DisplayName("a rate the owner typed is used for that bill")
    void ownerOverride() {
        String token = provisionOwner("pro2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID resident = join(token, hostel, "2025-12-25", 6000, 250);

        Map<String, Object> row = proration(token, hostel, resident);
        assertThat(new java.math.BigDecimal(row.get("amount").toString()))
                .as("7 days at the owner's 250").isEqualByComparingTo("1750.00");
    }

    @Test
    @DisplayName("a 5,500 month prorates to paise, not a rounded rupee")
    void rounding() {
        String token = provisionOwner("pro3-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID resident = join(token, hostel, "2025-12-25", 5500, null);

        Map<String, Object> row = proration(token, hostel, resident);
        assertThat(new java.math.BigDecimal(row.get("amount").toString()))
                .as("7 x 183.33").isEqualByComparingTo("1283.31");
    }
}
