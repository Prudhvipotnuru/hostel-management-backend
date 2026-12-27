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
 * Two rent changes can land on the same next-cycle date - a room change, then
 * the room's rates applied to its residents. The second replaces the first
 * rather than colliding with it.
 */
class RentTermsScheduleTest extends ApiTestSupport {

    @Test
    @DisplayName("a room change then a room-rate change on the same boundary both succeed")
    void twoChangesSameBoundary() {
        String token = provisionOwner("sched-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID roomA = createRoom(token, hostel, "A-1", 1);
        UUID roomB = createRoom(token, hostel, "B-1", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bedA = beds.stream().filter(b -> roomA.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        UUID bedB = beds.stream().filter(b -> roomB.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        UUID resident = checkIn(token, hostel, "Mover", uniquePhone("51"), bedA, 5000);

        Res moved = post("/api/v1/residents/" + resident + "/room-changes",
                Map.of("bedId", bedB.toString(), "newMonthlyRent", 7500), token, hostel);
        assertThat(moved.status).as("body: %s", moved.body).isEqualTo(200);

        Map<String, Object> rates = new HashMap<>();
        rates.put("monthlyRent", 8000);
        rates.put("dailyRate", 300);
        rates.put("applyToResidents", true);
        Res applied = patch("/api/v1/rooms/" + roomB + "/rates", rates, token, hostel);
        assertThat(applied.status).as("second change on the same boundary: %s", applied.body).isEqualTo(200);

        Res profile = get("/api/v1/residents/" + resident, token, hostel);
        assertThat(new BigDecimal(profile.body.get("monthlyRent").toString()))
                .as("the later change wins").isEqualByComparingTo("8000");
    }

    @Test
    @DisplayName("a daily stay follows the room's daily rate and is split at today")
    void dailyStayFollowsTheDailyRate() {
        String token = provisionOwner("sched5-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "D-1", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bed = beds.stream().filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Daily Abhishek");
        body.put("phoneNumber", uniquePhone("86"));
        body.put("joinedOn", today.minusDays(1).toString());
        body.put("billingMethod", "JOINING_DATE");
        body.put("billingMode", "DAILY");
        body.put("stayDays", 5);
        body.put("dailyRate", 300);
        body.put("bedId", bed.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        Map<String, Object> rates = new HashMap<>();
        rates.put("dailyRate", 350);
        rates.put("applyToResidents", true);
        rates.put("rentChange", "SPLIT");
        Res applied = patch("/api/v1/rooms/" + room + "/rates", rates, token, hostel);
        assertThat(applied.status).as("body: %s", applied.body).isEqualTo(200);

        List<Map<String, Object>> after = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .toList();
        java.math.BigDecimal oldPart = after.stream()
                .filter(r -> r.get("periodEnd").toString().startsWith(today.toString()))
                .map(r -> new BigDecimal(String.valueOf(r.get("amount")))).findFirst().orElse(null);
        java.math.BigDecimal newPart = after.stream()
                .filter(r -> r.get("periodStart").toString().startsWith(today.toString()))
                .map(r -> new BigDecimal(String.valueOf(r.get("amount")))).findFirst().orElse(null);
        assertThat(oldPart).as("1 day already stayed at 300").isEqualByComparingTo("300");
        assertThat(newPart).as("4 days left at 350").isEqualByComparingTo("1400");

        Map<String, Object> detail = get("/api/v1/residents/" + resident, token, hostel).body;
        assertThat(detail.get("billingMode")).as("still a daily stay").isEqualTo("DAILY");
    }

    @Test
    @DisplayName("the owner can set the per-day rate for the days before today")
    void oldRateOverride() {
        String token = provisionOwner("sched6-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "D-2", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bed = beds.stream().filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Old Rate");
        body.put("phoneNumber", uniquePhone("87"));
        body.put("joinedOn", today.minusDays(9).toString());
        body.put("billingMethod", "JOINING_DATE");
        body.put("monthlyRent", 6000);
        body.put("dailyRate", 230);
        body.put("bedId", bed.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        Map<String, Object> rates = new HashMap<>();
        rates.put("monthlyRent", 7200);
        rates.put("applyToResidents", true);
        rates.put("rentChange", "SPLIT");
        rates.put("prorationRate", 240);
        rates.put("oldRates", Map.of(resident.toString(), 235));
        Res applied = patch("/api/v1/rooms/" + room + "/rates", rates, token, hostel);
        assertThat(applied.status).as("body: %s", applied.body).isEqualTo(200);

        List<Map<String, Object>> after = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId")))).toList();
        java.math.BigDecimal oldPart = after.stream()
                .filter(r -> r.get("periodEnd").toString().startsWith(today.toString()))
                .map(r -> new BigDecimal(String.valueOf(r.get("amount")))).findFirst().orElse(null);
        java.math.BigDecimal newPart = after.stream()
                .filter(r -> r.get("periodStart").toString().startsWith(today.toString()))
                .map(r -> new BigDecimal(String.valueOf(r.get("amount")))).findFirst().orElse(null);
        assertThat(oldPart).as("9 days at the owner's 235").isEqualByComparingTo("2115");
        assertThat(newPart).as("the rest of the cycle at 240").isEqualByComparingTo("5280");
    }

    @Test
    @DisplayName("the next cycle, already raised at check-in, follows the new rent")
    void nextCycleFollowsTheNewRent() {
        String token = provisionOwner("sched7-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "N-1", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bed = beds.stream().filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));

        // joined mid-cycle: check-in raises the proration AND the first full cycle
        int cycleDay = today.plusDays(10).getDayOfMonth();
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Next Cycle");
        body.put("phoneNumber", uniquePhone("88"));
        body.put("joinedOn", today.minusDays(9).toString());
        body.put("billingMethod", "CUSTOM_DAY");
        body.put("cycleDay", cycleDay);
        body.put("monthlyRent", 6000);
        body.put("bedId", bed.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        List<Map<String, Object>> before = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> "CYCLE_RENT".equals(String.valueOf(r.get("recordType"))))
                .toList();
        assertThat(before).as("the first full cycle is raised at check-in").hasSize(1);
        assertThat(new BigDecimal(before.get(0).get("amount").toString())).isEqualByComparingTo("6000");

        Map<String, Object> rates = new HashMap<>();
        rates.put("monthlyRent", 7200);
        rates.put("applyToResidents", true);
        rates.put("rentChange", "SPLIT");
        Res applied = patch("/api/v1/rooms/" + room + "/rates", rates, token, hostel);
        assertThat(applied.status).as("body: %s", applied.body).isEqualTo(200);

        List<Map<String, Object>> after = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> "CYCLE_RENT".equals(String.valueOf(r.get("recordType"))))
                .toList();
        assertThat(after).as("still one full cycle").hasSize(1);
        assertThat(new BigDecimal(after.get(0).get("amount").toString()))
                .as("the next month now bills 7200, not the old 6000").isEqualByComparingTo("7200");
    }

    @Test
    @DisplayName("a rounded per-day rate is used for the new part of the split")
    void splitUsesTheRoundedRate() {
        String token = provisionOwner("sched4-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "S-2", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bed = beds.stream().filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Rounded");
        body.put("phoneNumber", uniquePhone("85"));
        body.put("joinedOn", today.minusDays(10).toString());
        body.put("billingMethod", "JOINING_DATE");
        body.put("monthlyRent", 6000);
        body.put("bedId", bed.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        Map<String, Object> rates = new HashMap<>();
        rates.put("monthlyRent", 9000);
        rates.put("dailyRate", 300);
        rates.put("applyToResidents", true);
        rates.put("rentChange", "SPLIT");
        rates.put("prorationRate", 350);   // rounded up from 9000/30 = 300
        Res applied = patch("/api/v1/rooms/" + room + "/rates", rates, token, hostel);
        assertThat(applied.status).as("body: %s", applied.body).isEqualTo(200);

        List<Map<String, Object>> cycles = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> "CYCLE_RENT".equals(String.valueOf(r.get("recordType"))))
                .sorted((a, b) -> String.valueOf(a.get("periodStart")).compareTo(String.valueOf(b.get("periodStart"))))
                .toList();
        assertThat(cycles).hasSize(2);
        assertThat(new BigDecimal(cycles.get(0).get("amount").toString())).isEqualByComparingTo("1935.48");
        assertThat(new BigDecimal(cycles.get(1).get("amount").toString()))
                .as("21 days x 350").isEqualByComparingTo("7350");
    }

    @Test
    @DisplayName("applying a room's rent from today splits every resident's current cycle")
    void splitFromToday() {
        String token = provisionOwner("sched3-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "S-1", 2);
        List<Map<String, Object>> beds = beds(token, hostel);
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));

        List<UUID> residents = new java.util.ArrayList<>();
        for (int i = 0; i < 2; i++) {
            UUID bed = beds.stream().filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                    .map(b -> UUID.fromString(b.get("id").toString())).toList().get(i);
            Map<String, Object> body = new HashMap<>();
            body.put("fullName", "Split " + i);
            body.put("phoneNumber", uniquePhone("8" + i));
            body.put("joinedOn", today.minusDays(10).toString());
            body.put("billingMethod", "JOINING_DATE");
            body.put("monthlyRent", 6000);
            body.put("bedId", bed.toString());
            residents.add(UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString()));
        }

        Map<String, Object> rates = new HashMap<>();
        rates.put("monthlyRent", 9000);
        rates.put("dailyRate", 300);
        rates.put("applyToResidents", true);
        rates.put("rentChange", "SPLIT");
        Res applied = patch("/api/v1/rooms/" + room + "/rates", rates, token, hostel);
        assertThat(applied.status).as("body: %s", applied.body).isEqualTo(200);

        for (UUID resident : residents) {
            List<Map<String, Object>> cycles = getList("/api/v1/rent-records", token, hostel).stream()
                    .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                    .filter(r -> "CYCLE_RENT".equals(String.valueOf(r.get("recordType"))))
                    .toList();
            assertThat(cycles).as("each resident's cycle is cut in two").hasSize(2);
            java.math.BigDecimal total = cycles.stream()
                    .map(r -> new BigDecimal(String.valueOf(r.get("amount"))))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(total).as("10/31 of 6000 + 21/31 of 9000").isEqualByComparingTo("8032.25");
        }
    }

    @Test
    @DisplayName("a daily stay follows the room's daily rate, not its monthly rent")
    void dailyStayFollowsTheDailyRateOnly() {
        String token = provisionOwner("sched2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "D-1", 1);
        UUID bed = beds(token, hostel).stream()
                .filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Daily One");
        body.put("phoneNumber", uniquePhone("52"));
        body.put("joinedOn", java.time.LocalDate.now().toString());
        body.put("billingMethod", "JOINING_DATE");
        body.put("billingMode", "DAILY");
        body.put("stayDays", 4);
        body.put("dailyRate", 250);
        body.put("bedId", bed.toString());
        Res created = post("/api/v1/residents", body, token, hostel);
        assertThat(created.status).as("body: %s", created.body).isEqualTo(201);

        Map<String, Object> rates = new HashMap<>();
        rates.put("monthlyRent", 9000);
        rates.put("dailyRate", 300);
        rates.put("applyToResidents", true);
        Res applied = patch("/api/v1/rooms/" + room + "/rates", rates, token, hostel);
        assertThat(applied.status).isEqualTo(200);

        Res profile = get("/api/v1/residents/" + created.body.get("id"), token, hostel);
        assertThat(new BigDecimal(profile.body.get("dailyRate").toString()))
                .as("the room's daily rate, not the monthly one").isEqualByComparingTo("300");
        assertThat(profile.body.get("billingMode")).isEqualTo("DAILY");
        // his stay re-prices from today: 4 days at 300, nothing at the old 250
        java.math.BigDecimal charged = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> String.valueOf(created.body.get("id")).equals(String.valueOf(r.get("residentId"))))
                .map(r -> new BigDecimal(String.valueOf(r.get("amount"))))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(charged).as("4 days x 300").isEqualByComparingTo("1200");
    }
}
