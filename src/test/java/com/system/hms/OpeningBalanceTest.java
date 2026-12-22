package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Migrating a resident who existed before the system did: real join date,
 * billing from the cutover, and the balance carried over at check-in.
 */
class OpeningBalanceTest extends ApiTestSupport {

    private record Case(String token, UUID hostel, UUID resident) {}

    private Case migratedResident(String joinedOn, String billingStartOn, Double openingBalance) {
        String token = provisionOwner("opening-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5000);
        createRoom(token, hostel, "O-1", 1);
        Object bed = beds(token, hostel).get(0).get("id");
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Opening Case");
        body.put("phoneNumber", uniquePhone("95"));
        body.put("joinedOn", joinedOn);
        body.put("billingStartOn", billingStartOn);
        body.put("billingMethod", "FIRST_OF_MONTH");
        body.put("monthlyRent", 5500);
        body.put("dailyRate", 300);
        body.put("bedId", bed);
        if (openingBalance != null) body.put("openingBalance", openingBalance);
        Res created = post("/api/v1/residents", body, token, hostel);
        assertThat(created.status).as("check-in -> %s %s", created.status, created.body).isEqualTo(201);
        return new Case(token, hostel, UUID.fromString((String) created.body.get("id")));
    }

    private Map<String, Object> detail(Case c) {
        return get("/api/v1/residents/" + c.resident(), c.token(), c.hostel()).body;
    }

    private List<Map<String, Object>> records(Case c) {
        return getList("/api/v1/rent-records", c.token(), c.hostel());
    }

    private static BigDecimal dec(Object v) {
        return v == null ? BigDecimal.ZERO : new BigDecimal(v.toString());
    }

    @Test
    @DisplayName("check-in carries the balance they already owed, and billing starts at the cutover")
    void openingBalanceAtCheckIn() {
        Case c = migratedResident("2023-03-14", "2026-01-01", 11000.0);

        assertThat(String.valueOf(detail(c).get("joinedOn")))
                .as("the real join date is kept").startsWith("2023-03-14");

        List<Map<String, Object>> rows = records(c);
        assertThat(rows.stream().anyMatch(r -> "OPENING_BALANCE".equals(r.get("recordType"))))
                .as("the carried-over balance is a ledger line").isTrue();
        for (Map<String, Object> r : rows) {
            if ("OPENING_BALANCE".equals(r.get("recordType"))) {
                assertThat(dec(r.get("amount"))).isEqualByComparingTo("11000");
                assertThat(String.valueOf(r.get("dueDate"))).as("dated at the cutover").startsWith("2026-01-01");
            } else {
                assertThat(String.valueOf(r.get("periodStart")))
                        .as("nothing is charged before the cutover").startsWith("2026-01");
            }
        }

        Map<String, Object> d = detail(c);
        assertThat(dec(d.get("totalRent"))).as("cutover cycle plus the carried balance")
                .isGreaterThanOrEqualTo(new BigDecimal("11000"));
        assertThat(dec(d.get("amountDue"))).isEqualByComparingTo(dec(d.get("totalRent")));
        assertThat(dec(d.get("totalPaid"))).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("a payment against the carried balance settles it like any charge")
    void paymentSettlesIt() {
        Case c = migratedResident("2023-03-14", "2026-01-01", 11000.0);
        BigDecimal due = dec(detail(c).get("amountDue"));
        assertThat(due).isGreaterThanOrEqualTo(new BigDecimal("11000"));

        assertThat(recordPayment(c.token(), c.hostel(), c.resident(), due.doubleValue()).is2xx()).isTrue();
        Map<String, Object> settled = detail(c);
        assertThat(dec(settled.get("amountDue"))).as("settled").isEqualByComparingTo("0");
        assertThat(dec(settled.get("rentCredit"))).as("no phantom credit").isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("a normal check-in creates no opening balance")
    void normalCheckInHasNone() {
        Case c = migratedResident("2026-01-01", "2026-01-01", null);
        assertThat(records(c).stream().noneMatch(r -> "OPENING_BALANCE".equals(r.get("recordType"))))
                .as("nothing carried over for a resident who starts today").isTrue();
    }

    @Test
    @DisplayName("billing cannot start before the resident joined")
    void rejectsBillingBeforeJoining() {
        String token = provisionOwner("opening-bad-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5000);
        createRoom(token, hostel, "O-2", 1);
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Bad Case");
        body.put("phoneNumber", uniquePhone("96"));
        body.put("joinedOn", "2026-01-01");
        body.put("billingStartOn", "2025-06-01");
        body.put("billingMethod", "FIRST_OF_MONTH");
        body.put("monthlyRent", 5000);
        body.put("dailyRate", 300);
        assertThat(post("/api/v1/residents", body, token, hostel).status).isEqualTo(400);
    }

    @Test
    @DisplayName("an opening balance of zero is rejected")
    void rejectsZero() {
        String token = provisionOwner("opening-zero-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5000);
        createRoom(token, hostel, "O-3", 1);
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Zero Case");
        body.put("phoneNumber", uniquePhone("98"));
        body.put("joinedOn", "2023-03-14");
        body.put("billingStartOn", "2026-01-01");
        body.put("billingMethod", "FIRST_OF_MONTH");
        body.put("monthlyRent", 5000);
        body.put("dailyRate", 300);
        body.put("openingBalance", 0);
        assertThat(post("/api/v1/residents", body, token, hostel).status).isEqualTo(400);
    }
}
