package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** One owner must never see another owner's hostel or residents. */
class TenantIsolationTest extends ApiTestSupport {

    @Test
    @DisplayName("owner B cannot read owner A's residents, dashboard or profile")
    void otherOwnerIsLockedOut() {
        String tokenA = provisionOwner("owner-a-" + UUID.randomUUID() + "@test.local");
        UUID hostelA = createHostel(tokenA, 5000);
        createRoom(tokenA, hostelA, "301", 2);
        Object bedId = beds(tokenA, hostelA).get(0).get("id");
        UUID residentA = checkIn(tokenA, hostelA, "Private Person",
                "93" + System.nanoTime() % 1000000000L, bedId, 5000);

        String tokenB = provisionOwner("owner-b-" + UUID.randomUUID() + "@test.local");

        assertThat(get("/api/v1/residents", tokenB, hostelA).is4xx())
                .as("listing another tenant's residents").isTrue();
        assertThat(get("/api/v1/dashboard", tokenB, hostelA).is4xx())
                .as("reading another tenant's dashboard").isTrue();
        assertThat(get("/api/v1/residents/" + residentA, tokenB, hostelA).is4xx())
                .as("reading another tenant's resident profile").isTrue();
    }

    @Test
    @DisplayName("requests without a token are rejected")
    void anonymousRequestsAreRejected() {
        assertThat(get("/api/v1/residents", null, UUID.randomUUID()).status)
                .isIn(401, 403);
    }
}
