package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Checking out mid-period charges only the days the resident was actually there. */
class CheckoutSettlementTest extends ApiTestSupport {

    private Map<String, Object> charge(String token, UUID hostel, UUID resident) {
        return getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> "CYCLE_RENT".equals(String.valueOf(r.get("recordType")))
                        || "PRORATION".equals(String.valueOf(r.get("recordType"))))
                .findFirst().orElseThrow(() -> new AssertionError("no charge"));
    }

    @Test
    @DisplayName("a monthly cycle is cut at the checkout date")
    void monthlyMidCycle() {
        String token = provisionOwner("set-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Leaver");
        body.put("phoneNumber", uniquePhone("61"));
        body.put("joinedOn", "2025-12-01");
        body.put("billingMethod", "FIRST_OF_MONTH");
        body.put("monthlyRent", 6000);
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        assertThat(new BigDecimal(charge(token, hostel, resident).get("amount").toString()))
                .as("full cycle before checkout").isEqualByComparingTo("6000");

        Res out = post("/api/v1/residents/" + resident + "/checkouts",
                Map.of("checkedOutOn", "2025-12-11"), token, hostel);
        assertThat(out.status).as("body: %s", out.body).isEqualTo(200);

        Map<String, Object> after = charge(token, hostel, resident);
        assertThat(new BigDecimal(after.get("amount").toString()))
                .as("10 of the 31 days of December = 6000 x 10 / 31").isEqualByComparingTo("1935.48");
        assertThat(String.valueOf(after.get("periodEnd"))).startsWith("2025-12-11");
        Map<?, ?> settlement = (Map<?, ?>) out.body.get("settlement");
        assertThat(settlement.get("settled")).isEqualTo(true);
        assertThat(new BigDecimal(String.valueOf(settlement.get("difference")))).isEqualByComparingTo("4064.52");
    }

    @Test
    @DisplayName("checking out the day the rent changed charges only the days stayed")
    void checkoutOnTheSplitDay() {
        String token = provisionOwner("set5-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "CS-1", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bed = beds.stream().filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Split Day");
        body.put("phoneNumber", uniquePhone("65"));
        body.put("joinedOn", today.minusDays(9).toString());
        body.put("billingMethod", "JOINING_DATE");
        body.put("monthlyRent", 6000);
        body.put("bedId", bed.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        Map<String, Object> rates = new HashMap<>();
        rates.put("monthlyRent", 7200);
        rates.put("applyToResidents", true);
        rates.put("rentChange", "SPLIT");
        patch("/api/v1/rooms/" + room + "/rates", rates, token, hostel);

        post("/api/v1/residents/" + resident + "/checkouts", Map.of("checkedOutOn", today.toString()), token, hostel);

        List<Map<String, Object>> after = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .toList();
        java.math.BigDecimal charged = after.stream()
                .map(r -> new BigDecimal(String.valueOf(r.get("amount"))))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(after).as("the new half he never stayed in is gone").hasSize(1);
        assertThat(charged).as("9 days of 6000 over 31").isEqualByComparingTo("1741.94");
    }

    @Test
    @DisplayName("checking out on the cycle start leaves the bill alone")
    void monthlyOnBoundary() {
        String token = provisionOwner("set2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Boundary");
        body.put("phoneNumber", uniquePhone("62"));
        body.put("joinedOn", "2025-12-01");
        body.put("billingMethod", "FIRST_OF_MONTH");
        body.put("monthlyRent", 6000);
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        Res out = post("/api/v1/residents/" + resident + "/checkouts",
                Map.of("checkedOutOn", "2026-01-01"), token, hostel);
        assertThat(out.status).isEqualTo(200);
        assertThat(new BigDecimal(charge(token, hostel, resident).get("amount").toString()))
                .isEqualByComparingTo("6000");
    }

    @Test
    @DisplayName("a daily stay is charged the days he stayed, not the days he booked")
    void dailyLeavesEarly() {
        String token = provisionOwner("set3-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Daily Leaver");
        body.put("phoneNumber", uniquePhone("63"));
        body.put("joinedOn", "2025-12-20");
        body.put("billingMethod", "JOINING_DATE");
        body.put("billingMode", "DAILY");
        body.put("stayDays", 5);
        body.put("dailyRate", 250);
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        assertThat(new BigDecimal(charge(token, hostel, resident).get("amount").toString()))
                .as("5 days booked").isEqualByComparingTo("1250");

        Res out = post("/api/v1/residents/" + resident + "/checkouts",
                Map.of("checkedOutOn", "2025-12-23"), token, hostel);
        assertThat(out.status).as("body: %s", out.body).isEqualTo(200);

        assertThat(new BigDecimal(charge(token, hostel, resident).get("amount").toString()))
                .as("3 days stayed = 750").isEqualByComparingTo("750");
    }

    @Test
    @DisplayName("a daily stay that runs over is charged for the extra days")
    void dailyStaysLonger() {
        String token = provisionOwner("set4-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Daily Stayer");
        body.put("phoneNumber", uniquePhone("64"));
        body.put("joinedOn", "2025-12-20");
        body.put("billingMethod", "JOINING_DATE");
        body.put("billingMode", "DAILY");
        body.put("stayDays", 3);
        body.put("dailyRate", 250);
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        post("/api/v1/residents/" + resident + "/checkouts", Map.of("checkedOutOn", "2025-12-26"), token, hostel);

        assertThat(new BigDecimal(charge(token, hostel, resident).get("amount").toString()))
                .as("6 days stayed = 1500").isEqualByComparingTo("1500");
    }
}
