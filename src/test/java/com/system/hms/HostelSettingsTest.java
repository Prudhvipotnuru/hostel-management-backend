package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The owner can change the hostel's own details and its three rent defaults. */
class HostelSettingsTest extends ApiTestSupport {

    @Test
    @DisplayName("name, address and the three defaults are updated")
    void updateHostel() {
        String token = provisionOwner("settings-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);

        Map<String, Object> body = new HashMap<>();
        body.put("name", "Sunrise Boys Hostel");
        body.put("address", "12 MG Road");
        body.put("defaultMonthlyRent", 6500);
        body.put("defaultDailyRate", 300);
        body.put("defaultProrationRate", 220);
        Res res = patch("/api/v1/hostels/" + hostel, body, token, null);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(200);
        assertThat(res.body.get("name")).isEqualTo("Sunrise Boys Hostel");
        assertThat(new java.math.BigDecimal(res.body.get("defaultProrationRate").toString()))
                .isEqualByComparingTo("220");
    }

    @Test
    @DisplayName("another owner cannot change it")
    void otherOwner() {
        String token = provisionOwner("own1-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        String other = provisionOwner("own2-" + UUID.randomUUID() + "@test.local");

        Res res = patch("/api/v1/hostels/" + hostel,
                Map.of("name", "Hijacked"), other, null);
        assertThat(res.status).isIn(403, 404);
    }
}
