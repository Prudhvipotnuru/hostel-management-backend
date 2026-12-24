package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The same filled form must create one payment, however many times it arrives.
 */
class PaymentIdempotencyTest extends ApiTestSupport {

    private Map<String, Object> payment(UUID residentId) {
        return Map.of("residentId", residentId.toString(), "amount", 1000,
                "paymentDate", LocalDate.now().toString(), "method", "UPI");
    }

    @Test
    @DisplayName("the same Idempotency-Key creates one payment, not two")
    void sameKey() {
        String token = provisionOwner("idem-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID resident = checkIn(token, hostel, "Idem Test", uniquePhone("60"), null, 5500);
        String key = UUID.randomUUID().toString();

        Res first = send("POST", "/api/v1/payments", payment(resident), token, hostel, "Idempotency-Key", key);
        Res second = send("POST", "/api/v1/payments", payment(resident), token, hostel, "Idempotency-Key", key);

        assertThat(first.status).isIn(200, 201);
        assertThat(second.status).as("a repeat is not an error").isIn(200, 201);
        assertThat(second.body.get("paymentId")).as("same payment").isEqualTo(first.body.get("paymentId"));
        assertThat(Double.parseDouble(balanceOf(token, hostel, resident).get("totalPayments").toString()))
                .as("money counted once").isEqualTo(1000.0);
    }

    @Test
    @DisplayName("different keys are two different payments")
    void differentKeys() {
        String token = provisionOwner("idem2-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID resident = checkIn(token, hostel, "Idem Two", uniquePhone("61"), null, 5500);

        send("POST", "/api/v1/payments", payment(resident), token, hostel, "Idempotency-Key", UUID.randomUUID().toString());
        send("POST", "/api/v1/payments", payment(resident), token, hostel, "Idempotency-Key", UUID.randomUUID().toString());

        assertThat(Double.parseDouble(balanceOf(token, hostel, resident).get("totalPayments").toString()))
                .as("two real payments").isEqualTo(2000.0);
    }

    @Test
    @DisplayName("a payment with no key still works, and twice means two payments")
    void noKey() {
        String token = provisionOwner("idem3-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5500);
        UUID resident = checkIn(token, hostel, "No Key", uniquePhone("62"), null, 5500);

        post("/api/v1/payments", payment(resident), token, hostel);
        post("/api/v1/payments", payment(resident), token, hostel);

        assertThat(Double.parseDouble(balanceOf(token, hostel, resident).get("totalPayments").toString()))
                .isEqualTo(2000.0);
    }
}
