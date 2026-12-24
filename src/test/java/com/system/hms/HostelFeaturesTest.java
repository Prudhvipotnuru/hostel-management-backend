package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A feature exists for a hostel only when a row grants it.
 *
 * <p>The rows are written by hand when a deal is agreed, so there is no endpoint
 * that creates them - and a key the app does not know must not break the list.
 */
class HostelFeaturesTest extends ApiTestSupport {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    @DisplayName("a hostel starts with no optional features")
    void startsEmpty() {
        String token = provisionOwner("features-" + UUID.randomUUID() + "@test.local");
        createHostel(token, 5500);
        assertThat(featuresOf(token)).isEmpty();
    }

    @Test
    @DisplayName("inserting a row grants the feature, deleting it takes it back")
    void grantAndRevoke() {
        String token = provisionOwner("grant-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        assertThat(featuresOf(token)).isEmpty();

        jdbc.update("INSERT INTO hostel_features (hostel_id, feature_key, note) VALUES (?, ?, ?)",
                hostel, "AUTO_REMINDERS", "paid plan");
        assertThat(featuresOf(token)).containsExactly("AUTO_REMINDERS");

        jdbc.update("DELETE FROM hostel_features WHERE hostel_id = ?", hostel);
        assertThat(featuresOf(token)).isEmpty();
    }

    @Test
    @DisplayName("an unknown key is ignored rather than shown")
    void unknownKey() {
        String token = provisionOwner("typo-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        jdbc.update("INSERT INTO hostel_features (hostel_id, feature_key) VALUES (?, ?)",
                hostel, "AUTO_REMINDER");   // missing the S

        assertThat(featuresOf(token)).as("a typo must not appear as a granted feature").isEmpty();
    }

    @SuppressWarnings("unchecked")
    private List<String> featuresOf(String token) {
        List<Map<String, Object>> hostels = getList("/api/v1/hostels", token, null);
        return (List<String>) hostels.get(0).get("features");
    }
}
