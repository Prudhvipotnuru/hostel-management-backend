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
                .as("a full cycle costs the monthly rent, not monthly/30 x 31").isEqualByComparingTo("9000");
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
        // the split is at today, so the two halves follow the period's real length
        java.time.LocalDate periodFrom = java.time.LocalDate.parse(String.valueOf(before.get(0).get("periodStart")));
        java.time.LocalDate periodTo = java.time.LocalDate.parse(String.valueOf(before.get(0).get("periodEnd")));
        long periodDays = java.time.temporal.ChronoUnit.DAYS.between(periodFrom, periodTo);
        long oldDays = java.time.temporal.ChronoUnit.DAYS.between(periodFrom, today);
        java.math.BigDecimal perDay = new BigDecimal(String.valueOf(before.get(0).get("amount")))
                .divide(BigDecimal.valueOf(periodDays), 4, java.math.RoundingMode.HALF_UP);
        assertThat(oldPart).as(oldDays + " days at the billed per-day rate").isNotNull();
        assertThat(oldPart).isEqualByComparingTo(
                perDay.multiply(BigDecimal.valueOf(oldDays)).setScale(2, java.math.RoundingMode.HALF_UP));
        assertThat(newPart).as("the rest of the period at the new rent").isNotNull();
        assertThat(newPart).isEqualByComparingTo(
                new BigDecimal("9000").divide(BigDecimal.valueOf(30), 4, java.math.RoundingMode.HALF_UP)
                        .multiply(BigDecimal.valueOf(periodDays - oldDays))
                        .setScale(2, java.math.RoundingMode.HALF_UP));
    }

    @Test
    @DisplayName("the old half keeps the per-day rate the first bill was raised at")
    void keepsTheOwnersPerDayRate() {
        String token = provisionOwner("spl5-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "A-5", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bed = beds.stream().filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        // joined 9 days ago, cycle on the day 10 days from now, and the owner
        // typed 230 a day at check-in - not 6000/30 = 200
        int cycleDay = today.plusDays(10).getDayOfMonth();
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Owner Rate");
        body.put("phoneNumber", uniquePhone("75"));
        body.put("joinedOn", today.minusDays(9).toString());
        body.put("billingMethod", "CUSTOM_DAY");
        body.put("cycleDay", cycleDay);
        body.put("monthlyRent", 6000);
        body.put("dailyRate", 230);
        body.put("bedId", bed.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        Map<String, Object> proration = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> "PRORATION".equals(String.valueOf(r.get("recordType"))))
                .findFirst().orElseThrow();
        assertThat(new BigDecimal(proration.get("amount").toString()))
                .as("19 days at the owner's 230 a day").isEqualByComparingTo("4370");

        Map<String, Object> rates = new HashMap<>();
        rates.put("monthlyRent", 7200);
        rates.put("dailyRate", 240);
        rates.put("applyToResidents", true);
        rates.put("rentChange", "SPLIT");
        rates.put("prorationRate", 240);
        Res applied = patch("/api/v1/rooms/" + room + "/rates", rates, token, hostel);
        assertThat(applied.status).as("body: %s", applied.body).isEqualTo(200);

        List<Map<String, Object>> cycles = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> r.get("periodEnd").toString().compareTo(today.toString()) >= 0)
                .filter(r -> r.get("periodStart").toString().compareTo(today.toString()) <= 0)
                .toList();
        java.math.BigDecimal oldPart = cycles.stream()
                .filter(r -> r.get("periodEnd").toString().startsWith(today.toString()))
                .map(r -> new BigDecimal(String.valueOf(r.get("amount"))))
                .findFirst().orElseThrow();
        java.math.BigDecimal newPart = cycles.stream()
                .filter(r -> r.get("periodStart").toString().startsWith(today.toString()))
                .map(r -> new BigDecimal(String.valueOf(r.get("amount"))))
                .findFirst().orElseThrow();
        assertThat(oldPart).as("9 days at 230, the rate he was billed").isEqualByComparingTo("2070");
        assertThat(newPart).as("10 days at 240").isEqualByComparingTo("2400");
    }

    @Test
    @DisplayName("a rent that does not change leaves the bill alone")
    void sameRentIsANoOp() {
        String token = provisionOwner("spl6-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID roomA = createRoom(token, hostel, "A-6", 1);
        UUID roomB = createRoom(token, hostel, "B-6", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bedA = beds.stream().filter(b -> roomA.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        UUID bedB = beds.stream().filter(b -> roomB.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Same Rent");
        body.put("phoneNumber", uniquePhone("76"));
        body.put("joinedOn", today.minusDays(10).toString());
        body.put("billingMethod", "JOINING_DATE");
        body.put("monthlyRent", 6000);
        body.put("bedId", bedA.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        Map<String, Object> move = new HashMap<>();
        move.put("bedId", bedB.toString());
        move.put("newMonthlyRent", 6000);
        move.put("rentChange", "SPLIT");
        Res res = post("/api/v1/residents/" + resident + "/room-changes", move, token, hostel);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(200);

        List<Map<String, Object>> after = cycles(token, hostel, resident);
        assertThat(after).as("no pointless split").hasSize(1);
        assertThat(new BigDecimal(after.get(0).get("amount").toString()))
                .as("still exactly the month's rent").isEqualByComparingTo("6000");
    }

    @Test
    @DisplayName("a second move the same day re-rates the part month, not a whole one")
    void secondMoveReRatesThePartMonth() {
        String token = provisionOwner("spl7-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID roomA = createRoom(token, hostel, "A-7", 1);
        UUID roomB = createRoom(token, hostel, "B-7", 1);
        UUID roomC = createRoom(token, hostel, "C-7", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        java.util.function.Function<UUID, UUID> bedOf = room -> beds.stream()
                .filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Two Moves");
        body.put("phoneNumber", uniquePhone("77"));
        body.put("joinedOn", today.minusDays(10).toString());
        body.put("billingMethod", "JOINING_DATE");
        body.put("monthlyRent", 6000);
        body.put("bedId", bedOf.apply(roomA).toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        Map<String, Object> first = new HashMap<>();
        first.put("bedId", bedOf.apply(roomB).toString());
        first.put("newMonthlyRent", 7200);
        first.put("rentChange", "SPLIT");
        post("/api/v1/residents/" + resident + "/room-changes", first, token, hostel);

        Map<String, Object> second = new HashMap<>();
        second.put("bedId", bedOf.apply(roomC).toString());
        second.put("newMonthlyRent", 7800);
        second.put("rentChange", "SPLIT");
        post("/api/v1/residents/" + resident + "/room-changes", second, token, hostel);

        List<Map<String, Object>> after = cycles(token, hostel, resident);
        assertThat(after).hasSize(2);
        BigDecimal total = after.stream().map(r -> new BigDecimal(String.valueOf(r.get("amount"))))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long totalDays = java.time.temporal.ChronoUnit.DAYS.between(today.minusDays(10),
                today.minusDays(10).plusMonths(1));
        BigDecimal expected = new BigDecimal("6000").divide(BigDecimal.valueOf(30), 4, java.math.RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(10))
                .add(new BigDecimal("7800").divide(BigDecimal.valueOf(30), 4, java.math.RoundingMode.HALF_UP)
                        .multiply(BigDecimal.valueOf(totalDays - 10)))
                .setScale(2, java.math.RoundingMode.HALF_UP);
        assertThat(total).as("10 days at 200 + the rest at 260, never a double month").isEqualByComparingTo(expected);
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
