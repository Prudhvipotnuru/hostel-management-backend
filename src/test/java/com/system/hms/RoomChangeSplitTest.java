package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Moving room on a different rent can split the cycle that is already billed. */
class RoomChangeSplitTest extends ApiTestSupport {

    private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));

    private List<Map<String, Object>> cycles(String token, UUID hostel, UUID resident) {
        return getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> "CYCLE_RENT".equals(String.valueOf(r.get("recordType"))))
                .sorted((a, b) -> String.valueOf(a.get("periodStart")).compareTo(String.valueOf(b.get("periodStart"))))
                .toList();
    }

    @Test
    @DisplayName("the cycle is cut at the move date: old rent before, new rent after")
    void splitsTheCycle() {
        String token = provisionOwner("spl-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID roomA = createRoom(token, hostel, "A-1", 1);
        UUID roomB = createRoom(token, hostel, "B-1", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bedA = beds.stream().filter(b -> roomA.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        UUID bedB = beds.stream().filter(b -> roomB.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Splitter");
        body.put("phoneNumber", uniquePhone("71"));
        body.put("joinedOn", today.minusDays(10).toString());   // cycle: joined -> joined + 1 month
        body.put("billingMethod", "JOINING_DATE");
        body.put("monthlyRent", 6000);
        body.put("bedId", bedA.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        assertThat(cycles(token, hostel, resident)).hasSize(1);
        assertThat(new BigDecimal(cycles(token, hostel, resident).get(0).get("amount").toString()))
                .isEqualByComparingTo("6000");

        Map<String, Object> move = new HashMap<>();
        move.put("bedId", bedB.toString());
        move.put("newMonthlyRent", 9000);
        move.put("rentChange", "SPLIT");
        Res res = post("/api/v1/residents/" + resident + "/room-changes", move, token, hostel);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(200);

        List<Map<String, Object>> after = cycles(token, hostel, resident);
        assertThat(after).as("the cycle is now two records").hasSize(2);
        // 10 days at 6000/30 = 2000, then 21 days at 9000/30 = 6300
        assertThat(new BigDecimal(after.get(0).get("amount").toString())).isEqualByComparingTo("2000");
        assertThat(new BigDecimal(after.get(1).get("amount").toString())).isEqualByComparingTo("6300");
        assertThat(String.valueOf(after.get(0).get("periodEnd"))).startsWith(today.toString());
        assertThat(String.valueOf(after.get(1).get("periodStart"))).startsWith(today.toString());
    }

    @Test
    @DisplayName("a split on the day the cycle started re-rates it instead of failing")
    void splitOnTheDayItStarted() {
        String token = provisionOwner("spl3-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID roomA = createRoom(token, hostel, "A-3", 1);
        UUID roomB = createRoom(token, hostel, "B-3", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bedA = beds.stream().filter(b -> roomA.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        UUID bedB = beds.stream().filter(b -> roomB.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Same Day");
        body.put("phoneNumber", uniquePhone("73"));
        body.put("joinedOn", today.toString());
        body.put("billingMethod", "JOINING_DATE");
        body.put("monthlyRent", 6000);
        body.put("bedId", bedA.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        Map<String, Object> move = new HashMap<>();
        move.put("bedId", bedB.toString());
        move.put("newMonthlyRent", 9000);
        move.put("rentChange", "SPLIT");
        Res res = post("/api/v1/residents/" + resident + "/room-changes", move, token, hostel);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(200);

        List<Map<String, Object>> after = cycles(token, hostel, resident);
        assertThat(after).as("one cycle, re-rated - not an empty half").hasSize(1);
        assertThat(new BigDecimal(after.get(0).get("amount").toString()))
                .as("the whole period at the new rent").isEqualByComparingTo("9300");
    }

    @Test
    @DisplayName("a resident on a prorated first period is split too")
    void splitsAProration() {
        String token = provisionOwner("spl4-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID roomA = createRoom(token, hostel, "A-4", 1);
        UUID roomB = createRoom(token, hostel, "B-4", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bedA = beds.stream().filter(b -> roomA.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        UUID bedB = beds.stream().filter(b -> roomB.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        // joined 10 days ago, billed to the 1st of the month: a PRORATION record covers today
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Prorated");
        body.put("phoneNumber", uniquePhone("74"));
        body.put("joinedOn", today.minusDays(10).toString());
        body.put("billingMethod", "FIRST_OF_MONTH");
        body.put("monthlyRent", 6000);
        body.put("bedId", bedA.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        List<Map<String, Object>> before = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> "PRORATION".equals(String.valueOf(r.get("recordType"))))
                .toList();
        assertThat(before).as("one prorated period").hasSize(1);

        Map<String, Object> move = new HashMap<>();
        move.put("bedId", bedB.toString());
        move.put("newMonthlyRent", 9000);
        move.put("rentChange", "SPLIT");
        Res res = post("/api/v1/residents/" + resident + "/room-changes", move, token, hostel);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(200);

        List<Map<String, Object>> after = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> !"CYCLE_RENT".equals(String.valueOf(r.get("recordType"))) || r.get("periodStart").toString().compareTo(today.toString()) <= 0)
                .toList();
        java.math.BigDecimal oldPart = after.stream()
                .filter(r -> r.get("periodEnd").toString().startsWith(today.toString()))
                .map(r -> new BigDecimal(String.valueOf(r.get("amount"))))
                .findFirst().orElse(null);
        java.math.BigDecimal newPart = after.stream()
                .filter(r -> r.get("periodStart").toString().startsWith(today.toString()))
                .map(r -> new BigDecimal(String.valueOf(r.get("amount"))))
                .findFirst().orElse(null);
        assertThat(oldPart).as("10 days at 6000/30").isNotNull();
        assertThat(oldPart).isEqualByComparingTo("2000");
        assertThat(newPart).as("the rest of the period at the new rent").isNotNull();
        assertThat(newPart).isEqualByComparingTo("1800");
    }

    @Test
    @DisplayName("without SPLIT the current cycle is untouched")
    void defaultWaitsForTheCycle() {
        String token = provisionOwner("spl2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID roomA = createRoom(token, hostel, "A-2", 1);
        UUID roomB = createRoom(token, hostel, "B-2", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bedA = beds.stream().filter(b -> roomA.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        UUID bedB = beds.stream().filter(b -> roomB.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Waiter");
        body.put("phoneNumber", uniquePhone("72"));
        body.put("joinedOn", today.minusDays(10).toString());
        body.put("billingMethod", "JOINING_DATE");
        body.put("monthlyRent", 6000);
        body.put("bedId", bedA.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        post("/api/v1/residents/" + resident + "/room-changes",
                Map.of("bedId", bedB.toString(), "newMonthlyRent", 9000), token, hostel);

        assertThat(cycles(token, hostel, resident)).hasSize(1);
        assertThat(new BigDecimal(cycles(token, hostel, resident).get(0).get("amount").toString()))
                .isEqualByComparingTo("6000");
    }
}
