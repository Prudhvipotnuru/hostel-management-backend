package com.system.hms;

import com.system.hms.rent.RentRecordService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A cycle that came due while the app was asleep must still be raised when it
 * wakes up - the daily cron does not replay a run it missed.
 */
class SchedulerCatchUpTest extends ApiTestSupport {

    @Autowired
    RentRecordService rentRecordService;

    @Test
    @DisplayName("a missed cycle is generated on the next run, and only once")
    void catchUp() {
        String token = provisionOwner("catchup-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Hemanth");
        body.put("phoneNumber", uniquePhone("55"));
        body.put("joinedOn", "2025-11-24");
        body.put("billingMethod", "CUSTOM_DAY");
        body.put("cycleDay", 24);
        body.put("monthlyRent", 6500);
        body.put("dailyRate", 300);
        Res created = post("/api/v1/residents", body, token, hostel);
        assertThat(created.status).as("body: %s", created.body).isEqualTo(201);
        UUID resident = UUID.fromString(created.body.get("id").toString());

        // the app was asleep on 24 Dec; it wakes on the 25th
        rentRecordService.generateForActiveResidents(LocalDate.of(2025, 12, 25));

        List<Map<String, Object>> rows = records(token, hostel, resident);
        assertThat(rows).anySatisfy(row -> {
            assertThat(String.valueOf(row.get("periodStart"))).startsWith("2025-12-24");
            assertThat(String.valueOf(row.get("periodEnd"))).startsWith("2026-01-24");
        });

        // running again changes nothing
        int before = rows.size();
        rentRecordService.generateForActiveResidents(LocalDate.of(2025, 12, 25));
        assertThat(records(token, hostel, resident)).hasSize(before);
    }

    private List<Map<String, Object>> records(String token, UUID hostel, UUID resident) {
        return getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .toList();
    }
}
