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
 * A resident who existed before the system did: real join date, billing starting
 * at the cutover, and a balance that came from a paper register.
 */
class OpeningBalanceTest extends ApiTestSupport {

    private record Case(String token, UUID hostel, UUID resident) {}

    private Case migratedResident(String joinedOn, String billingStartOn) {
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
        Res created = post("/api/v1/residents", body, token, hostel);
        assertThat(created.status).isEqualTo(201);
        return new Case(token, hostel, UUID.fromString((String) created.body.get("id")));
    }

    private Res setOpeningBalance(Case c, double amount, String asOf) {
        Map<String, Object> body = new HashMap<>();
        body.put("amount", amount);
        if (asOf != null) body.put("asOf", asOf);
        return post("/api/v1/residents/" + c.resident() + "/opening-balance", body, c.token(), c.hostel());
    }

    private Map<String, Object> detail(Case c) {
        return get("/api/v1/residents/" + c.resident(), c.token(), c.hostel()).body;
    }

    private static BigDecimal dec(Object v) {
        return v == null ? BigDecimal.ZERO : new BigDecimal(v.toString());
    }

    @Test
    @DisplayName("billing starts at the cutover, not at the real join date")
    void billingStartsAtCutover() {
        Case c = migratedResident("2023-03-14", "2026-01-01");

        assertThat(String.valueOf(detail(c).get("joinedOn")))
                .as("the real join date is kept").startsWith("2023-03-14");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = getList("/api/v1/rent-records", c.token(), c.hostel());
        assertThat(records).as("only one cycle is generated, from the cutover").hasSizeLessThanOrEqualTo(2);
        for (Map<String, Object> r : records) {
            assertThat(String.valueOf(r.get("periodStart")))
                    .as("nothing is charged before the cutover").startsWith("2026-01");
        }
    }

    @Test
    @DisplayName("an opening balance is the amount due, and is visible in the ledger")
    void openingBalanceIsCharged() {
        Case c = migratedResident("2023-03-14", "2026-01-01");
        Res created = setOpeningBalance(c, 11000, "2026-01-01");
        assertThat(created.is2xx()).as("POST -> %s %s", created.status, created.body).isTrue();

        Map<String, Object> d = detail(c);
        assertThat(dec(d.get("totalRent"))).as("the cutover cycle plus the opening balance")
                .isGreaterThanOrEqualTo(new BigDecimal("11000"));
        assertThat(dec(d.get("amountDue"))).isEqualByComparingTo(dec(d.get("totalRent")));
        assertThat(dec(d.get("totalPaid"))).isEqualByComparingTo("0");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = getList("/api/v1/rent-records", c.token(), c.hostel());
        assertThat(records.stream().anyMatch(r -> "OPENING_BALANCE".equals(r.get("recordType"))))
                .as("it appears as its own ledger line").isTrue();
    }

    @Test
    @DisplayName("a payment against an opening balance settles it like any charge")
    void paymentSettlesIt() {
        Case c = migratedResident("2023-03-14", "2026-01-01");
        setOpeningBalance(c, 11000, "2026-01-01");
        BigDecimal due = dec(detail(c).get("amountDue"));

        assertThat(recordPayment(c.token(), c.hostel(), c.resident(), due.doubleValue()).is2xx()).isTrue();
        Map<String, Object> settled = detail(c);
        assertThat(dec(settled.get("amountDue"))).as("settled").isEqualByComparingTo("0");
        assertThat(dec(settled.get("rentCredit"))).as("no phantom credit").isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("setting it again corrects the figure instead of stacking charges")
    void reSettingReplaces() {
        Case c = migratedResident("2023-03-14", "2026-01-01");
        setOpeningBalance(c, 11000, "2026-01-01");
        BigDecimal afterFirst = dec(detail(c).get("amountDue"));
        setOpeningBalance(c, 9000, "2026-01-01");
        BigDecimal afterSecond = dec(detail(c).get("amountDue"));

        assertThat(afterFirst.subtract(afterSecond))
                .as("2,000 less, not 9,000 more").isEqualByComparingTo("2000");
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
    @DisplayName("a non-positive opening balance is rejected")
    void rejectsNonPositive() {
        Case c = migratedResident("2023-03-14", "2026-01-01");
        assertThat(setOpeningBalance(c, 0, "2026-01-01").status).isEqualTo(400);
    }
}
