package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A phone number belongs to a resident of one hostel. Two hostels - even two
 * owners - may each have a resident with the same number; the same hostel may not.
 */
class PhoneUniquenessTest extends ApiTestSupport {

    @Test
    @DisplayName("two hostels can have a resident with the same phone number")
    void twoHostels() {
        String a = provisionOwner("ph-a-" + UUID.randomUUID() + "@test.local");
        String b = provisionOwner("ph-b-" + UUID.randomUUID() + "@test.local");
        UUID hostelA = createHostel(a, 5500);
        UUID hostelB = createHostel(b, 5500);
        String phone = "9" + String.valueOf(Math.abs(UUID.randomUUID().getMostSignificantBits())).substring(0, 9);

        Res first = post("/api/v1/residents", body("First", phone), a, hostelA);
        assertThat(first.status).as("body: %s", first.body).isEqualTo(201);

        Res second = post("/api/v1/residents", body("Second", phone), b, hostelB);
        assertThat(second.status).as("another hostel, same number: %s", second.body).isEqualTo(201);
    }

    @Test
    @DisplayName("the same hostel still refuses a duplicate phone number")
    void sameHostel() {
        String token = provisionOwner("ph-c-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        String phone = "9" + String.valueOf(Math.abs(UUID.randomUUID().getMostSignificantBits())).substring(0, 9);

        Res first = post("/api/v1/residents", body("First", phone), token, hostel);
        assertThat(first.status).isEqualTo(201);

        Res second = post("/api/v1/residents", body("Second", phone), token, hostel);
        assertThat(second.status).isEqualTo(409);
    }

    private java.util.Map<String, Object> body(String name, String phone) {
        return java.util.Map.of("fullName", name, "phoneNumber", phone,
                "joinedOn", "2025-12-20", "billingMethod", "JOINING_DATE", "monthlyRent", 5500);
    }
}
