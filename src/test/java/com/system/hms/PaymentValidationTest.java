package com.system.hms;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the API does with money input it should refuse.
 *
 * <p>The rent maths is covered elsewhere; this is about the door: a payment of
 * zero, a payment dated before the resident joined, a method nobody uses, a
 * resident who has already left. Each of those is a wrong number waiting to
 * happen, and each should come back as a clear 400 rather than a database error.
 */
class PaymentValidationTest extends ApiTestSupport {

    private String token;
    private UUID hostelId;

    @BeforeEach
    void setUp() {
        token = provisionOwner("validation-" + UUID.randomUUID() + "@test.local");
        hostelId = createHostel(token, 5500);
    }

    private Map<String, Object> payment(UUID residentId, Object amount, String date, String method) {
        Map<String, Object> body = new HashMap<>();
        body.put("residentId", residentId.toString());
        body.put("amount", amount);
        body.put("paymentDate", date);
        body.put("method", method);
        return body;
    }

    @Test
    @DisplayName("an amount that is zero, negative or missing is refused")
    void amounts() {
        UUID resident = checkIn(token, hostelId, "Amt Test", uniquePhone("90"), null, 5500);

        for (Object bad : new Object[]{0, -100, 0.001, null}) {
            Res res = post("/api/v1/payments",
                    payment(resident, bad, LocalDate.now().toString(), "UPI"), token, hostelId);
            assertThat(res.status).as("amount %s", bad).isEqualTo(400);
        }
        // and nothing was written
        assertThat(new java.math.BigDecimal(balanceOf(token, hostelId, resident).get("totalPayments").toString()).signum()).isZero();
    }

    @Test
    @DisplayName("an unknown payment method is refused with 400, not a database conflict")
    void method() {
        UUID resident = checkIn(token, hostelId, "Method Test", uniquePhone("91"), null, 5500);
        Res res = post("/api/v1/payments",
                payment(resident, 100, LocalDate.now().toString(), "JUNK"), token, hostelId);
        assertThat(res.status)
                .as("body: %s", res.body)
                .isEqualTo(400);
    }

    @Test
    @DisplayName("a payment dated before the resident joined is refused")
    void beforeJoining() {
        UUID resident = checkIn(token, hostelId, "Early Pay", uniquePhone("92"), null, 5500);
        Res res = post("/api/v1/payments",
                payment(resident, 100, LocalDate.now().minusYears(2).toString(), "UPI"), token, hostelId);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(400);
    }

    @Test
    @DisplayName("a payment dated in the future is refused")
    void futureDate() {
        UUID resident = checkIn(token, hostelId, "Future Pay", uniquePhone("93"), null, 5500);
        Res res = post("/api/v1/payments",
                payment(resident, 100, LocalDate.now().plusMonths(2).toString(), "UPI"), token, hostelId);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(400);
    }

    @Test
    @DisplayName("a resident who has checked out can still clear what he owes")
    void checkedOut() {
        UUID resident = checkIn(token, hostelId, "Left Already", uniquePhone("94"), null, 5500);
        post("/api/v1/residents/" + resident + "/checkouts",
                Map.of("checkedOutOn", LocalDate.now().toString()), token, hostelId);
        Res res = post("/api/v1/payments",
                payment(resident, 100, LocalDate.now().toString(), "UPI"), token, hostelId);
        assertThat(res.status).as("dues stay payable after checkout: %s", res.body).isEqualTo(201);
    }

    @Test
    @DisplayName("a payment to another hostel's resident is refused")
    void otherHostel() {
        String otherToken = provisionOwner("other-" + UUID.randomUUID() + "@test.local");
        UUID otherHostel = createHostel(otherToken, 5500);
        UUID foreign = checkIn(otherToken, otherHostel, "Someone Else", uniquePhone("95"), null, 5500);

        Res res = post("/api/v1/payments",
                payment(foreign, 100, LocalDate.now().toString(), "UPI"), token, hostelId);
        assertThat(res.status).as("body: %s", res.body).isIn(403, 404);
    }

    @Test
    @DisplayName("an absurd amount is refused rather than stored")
    void hugeAmount() {
        UUID resident = checkIn(token, hostelId, "Huge Pay", uniquePhone("96"), null, 5500);
        Res res = post("/api/v1/payments",
                payment(resident, 99_999_999, LocalDate.now().toString(), "UPI"), token, hostelId);
        assertThat(res.status).as("body: %s", res.body).isEqualTo(400);
    }
}
