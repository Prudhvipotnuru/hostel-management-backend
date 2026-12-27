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

/** The overview answers what came in, what was billed, who owes and how full the hostel is. */
class ReportsOverviewTest extends ApiTestSupport {

    private BigDecimal money(Object value) {
        return new BigDecimal(String.valueOf(value));
    }

    @Test
    @DisplayName("billed, collected, outstanding, occupancy and the monthly series add up")
    void overview() {
        String token = provisionOwner("rep-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID room = createRoom(token, hostel, "R-1", 2);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bed = beds.stream().filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        String today = LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Reported");
        body.put("phoneNumber", uniquePhone("91"));
        body.put("joinedOn", today);
        body.put("billingMethod", "JOINING_DATE");
        body.put("monthlyRent", 6000);
        body.put("bedId", bed.toString());
        UUID resident = UUID.fromString(post("/api/v1/residents", body, token, hostel).body.get("id").toString());

        post("/api/v1/payments", Map.of("residentId", resident.toString(), "amount", 2000,
                "paymentDate", today, "method", "CASH"), token, hostel);

        Res res = get("/api/v1/reports/overview", token, hostel);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(200);

        assertThat(money(res.body.get("billedThisMonth"))).isEqualByComparingTo("6000");
        assertThat(money(res.body.get("collectedThisMonth"))).isEqualByComparingTo("2000");
        assertThat(money(res.body.get("outstanding"))).isEqualByComparingTo("4000");

        @SuppressWarnings("unchecked")
        Map<String, Object> occupancy = (Map<String, Object>) res.body.get("occupancy");
        assertThat(occupancy.get("total")).isEqualTo(2);
        assertThat(occupancy.get("occupied")).isEqualTo(1);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> monthly = (List<Map<String, Object>>) res.body.get("monthly");
        assertThat(monthly).as("six months").hasSize(6);
        Map<String, Object> last = monthly.get(monthly.size() - 1);
        assertThat(money(last.get("billed"))).isEqualByComparingTo("6000");
        assertThat(money(last.get("collected"))).isEqualByComparingTo("2000");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> aging = (List<Map<String, Object>>) res.body.get("aging");
        assertThat(aging).hasSize(4);
        BigDecimal total = aging.stream().map(a -> money(a.get("amount"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(total).as("the buckets add up to what is owed").isEqualByComparingTo("4000");
    }

    @Test
    @DisplayName("an overpayer does not shrink what everyone else owes")
    void overpayerDoesNotReduceOutstanding() {
        String token = provisionOwner("rep4-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        String today = LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();

        Map<String, Object> owes = new HashMap<>();
        owes.put("fullName", "Owes");
        owes.put("phoneNumber", uniquePhone("92"));
        owes.put("joinedOn", today);
        owes.put("billingMethod", "JOINING_DATE");
        owes.put("monthlyRent", 6000);
        UUID a = UUID.fromString(post("/api/v1/residents", owes, token, hostel).body.get("id").toString());

        Map<String, Object> over = new HashMap<>();
        over.put("fullName", "Overpaid");
        over.put("phoneNumber", uniquePhone("93"));
        over.put("joinedOn", today);
        over.put("billingMethod", "JOINING_DATE");
        over.put("monthlyRent", 6000);
        UUID b = UUID.fromString(post("/api/v1/residents", over, token, hostel).body.get("id").toString());

        post("/api/v1/payments", Map.of("residentId", a.toString(), "amount", 2000, "paymentDate", today, "method", "CASH"), token, hostel);
        post("/api/v1/payments", Map.of("residentId", b.toString(), "amount", 7000, "paymentDate", today, "method", "CASH"), token, hostel);

        Res res = get("/api/v1/reports/overview", token, hostel);
        assertThat(money(res.body.get("outstanding")))
                .as("only the 4000 owed, not 3000").isEqualByComparingTo("4000");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> aging = (List<Map<String, Object>>) res.body.get("aging");
        BigDecimal agingTotal = aging.stream().map(x -> money(x.get("amount"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(agingTotal).as("the two must agree").isEqualByComparingTo("4000");
    }

    @Test
    @DisplayName("another owner cannot read it")
    void otherOwner() {
        String token = provisionOwner("rep2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        String other = provisionOwner("rep3-" + UUID.randomUUID() + "@test.local");
        UUID otherHostel = createHostel(other, 5500);

        Res res = get("/api/v1/reports/overview", other, otherHostel);
        assertThat(res.status).as("his own hostel is fine").isEqualTo(200);

        Res wrong = get("/api/v1/reports/overview", other, hostel);
        assertThat(wrong.status).isIn(403, 404);
    }
}
