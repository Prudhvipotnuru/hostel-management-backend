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
 * A feature belongs to the owner, not the building: he keeps it when he opens a
 * second hostel. Absent row = not granted, and a gated endpoint refuses.
 */
class OwnerFeaturesTest extends ApiTestSupport {

    @Autowired
    JdbcTemplate jdbc;

    private UUID ownerId(String token) {
        Map<String, Object> me = get("/api/v1/auth/me", token, null).body;
        return UUID.fromString(me.get("id").toString());
    }

    @SuppressWarnings("unchecked")
    private List<String> featuresOf(String token) {
        Map<String, Object> me = get("/api/v1/auth/me", token, null).body;
        return (List<String>) me.get("features");
    }

    @Test
    @DisplayName("a new owner has no optional features")
    void startsEmpty() {
        String token = provisionOwner("feat-" + UUID.randomUUID() + "@test.local");
        assertThat(featuresOf(token)).isEmpty();
    }

    @Test
    @DisplayName("a grant applies to every hostel the owner has")
    void grantCoversAllHostels() {
        String token = provisionOwner("grant-" + UUID.randomUUID() + "@test.local");
        createHostel(token, 5500);
        createHostel(token, 6000);

        jdbc.update("INSERT INTO owner_features (owner_id, feature_key, note) VALUES (?, ?, ?)",
                ownerId(token), "SECURITY_DEPOSITS", "paid plan");

        assertThat(featuresOf(token)).containsExactly("SECURITY_DEPOSITS");
    }

    @Test
    @DisplayName("security deposits are refused until granted")
    void depositsGated() {
        String token = provisionOwner("dep-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID resident = checkIn(token, hostel, "Dep Test", uniquePhone("70"), null, 5500);

        Res before = get("/api/v1/residents/" + resident + "/deposit-transactions", token, hostel);
        assertThat(before.status).as("not granted yet").isEqualTo(403);

        jdbc.update("INSERT INTO owner_features (owner_id, feature_key) VALUES (?, ?)",
                ownerId(token), "SECURITY_DEPOSITS");

        Res after = get("/api/v1/residents/" + resident + "/deposit-transactions", token, hostel);
        assertThat(after.status).as("granted").isEqualTo(200);
    }

    @Test
    @DisplayName("an unknown key is ignored rather than shown")
    void unknownKey() {
        String token = provisionOwner("typo-" + UUID.randomUUID() + "@test.local");
        jdbc.update("INSERT INTO owner_features (owner_id, feature_key) VALUES (?, ?)",
                ownerId(token), "AUTO_REMINDER");
        assertThat(featuresOf(token)).isEmpty();
    }
}
