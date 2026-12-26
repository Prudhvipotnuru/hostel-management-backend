package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The owner can round the first part-month bill; the record says what the rule gave. */
class ProrationAmountTest extends ApiTestSupport {

    private UUID join(String token, UUID hostel, String joinedOn, Object prorationAmount) {
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Round " + joinedOn);
        body.put("phoneNumber", uniquePhone("31"));
        body.put("joinedOn", joinedOn);
        body.put("billingMethod", "FIRST_OF_MONTH");
        body.put("monthlyRent", 5500);
        body.put("prorationAmount", prorationAmount);
        Res res = post("/api/v1/residents", body, token, hostel);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(201);
        return UUID.fromString(res.body.get("id").toString());
    }

    private Map<String, Object> proration(String token, UUID hostel, UUID resident) {
        return getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> "PRORATION".equals(String.valueOf(r.get("recordType"))))
                .findFirst().orElseThrow(() -> new AssertionError("no proration record"));
    }

    @Test
    @DisplayName("a rounded amount is what gets billed")
    void rounded() {
        String token = provisionOwner("rnd-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID resident = join(token, hostel, "2025-12-25", 1840);

        Map<String, Object> row = proration(token, hostel, resident);
        assertThat(new BigDecimal(row.get("amount").toString())).isEqualByComparingTo("1840.00");
    }

    @Test
    @DisplayName("no amount means the formula decides")
    void exact() {
        String token = provisionOwner("rnd2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID resident = join(token, hostel, "2025-12-25", null);

        Map<String, Object> row = proration(token, hostel, resident);
        assertThat(new BigDecimal(row.get("amount").toString())).isEqualByComparingTo("1283.31");
    }
}
