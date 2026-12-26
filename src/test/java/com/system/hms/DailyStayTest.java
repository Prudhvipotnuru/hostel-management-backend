package com.system.hms;

import com.system.hms.rent.RentRecordService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** A day-based stay is days x rate, one charge, and no cycles ever. */
class DailyStayTest extends ApiTestSupport {

    @Autowired
    RentRecordService rentRecordService;

    private Map<String, Object> body(String joinedOn, Object rate, Integer days) {
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Daily " + joinedOn);
        body.put("phoneNumber", uniquePhone("15"));
        body.put("joinedOn", joinedOn);
        body.put("billingMethod", "JOINING_DATE");
        body.put("billingMode", "DAILY");
        body.put("stayDays", days);
        body.put("dailyRate", rate);
        body.put("monthlyRent", 5500);
        return body;
    }

    @Test
    @DisplayName("5 days at 250 is one charge of 1,250")
    void oneCharge() {
        String token = provisionOwner("daily-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);

        Res created = post("/api/v1/residents", body("2025-12-20", 250, 5), token, hostel);
        assertThat(created.status).as("body: %s", created.body).isEqualTo(201);
        UUID resident = UUID.fromString(created.body.get("id").toString());

        List<Map<String, Object>> rows = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId")))).toList();
        assertThat(rows).hasSize(1);
        assertThat(new BigDecimal(rows.get(0).get("amount").toString())).isEqualByComparingTo("1250.00");
    }

    @Test
    @DisplayName("the scheduler never raises a cycle for a daily resident")
    void schedulerSkipsDaily() {
        String token = provisionOwner("daily2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        Res created = post("/api/v1/residents", body("2025-12-20", 250, 5), token, hostel);
        UUID resident = UUID.fromString(created.body.get("id").toString());

        rentRecordService.generateForActiveResidents(LocalDate.of(2026, 2, 1));

        long count = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId")))).count();
        assertThat(count).as("still just the one charge").isEqualTo(1);
    }

    @Test
    @DisplayName("a daily stay without days is refused")
    void needsDays() {
        String token = provisionOwner("daily3-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        Res res = post("/api/v1/residents", body("2025-12-20", 250, null), token, hostel);
        assertThat(res.status).isEqualTo(400);
    }
}
