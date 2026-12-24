package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A matrix over the combinations that decide rent: which month, which day of
 * the month, which billing cycle day, and what the resident then pays.
 *
 * <p>Asserts invariants rather than expected amounts, so every combination is
 * checked against the same rules: the balance is never negative, an unpaid
 * balance always has a due date, paying it off clears both, overpaying becomes
 * credit, and billing never starts before the resident joined.
 */
class RentMatrixTest extends ApiTestSupport {

    private static final int[] MONTHS = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
    private static final int[] JOIN_DAYS = {1, 15, 28, 29, 30, 31};
    private static final int[] CYCLE_DAYS = {1, 15, 28, 30, 31};
    private static final String[] PATTERNS = {"none", "partial", "exact", "over"};

    @Test
    @DisplayName("every combination of month, join day, cycle day and payment keeps the money consistent")
    void matrix() {
        String token = provisionOwner("matrix-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5000);
        createRoom(token, hostel, "M-1", 1);

        AtomicInteger scenarios = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();

        for (int month : MONTHS) {
            for (int joinDay : JOIN_DAYS) {
                // a past year: a resident cannot be paid before the day they joined, and
                // 28-31 December of the current year is still in the future
                LocalDate joined = LocalDate.of(2025, month, Math.min(joinDay, LocalDate.of(2025, month, 1).lengthOfMonth()));
                for (int cycleDay : CYCLE_DAYS) {
                    for (String pattern : PATTERNS) {
                        scenarios.incrementAndGet();
                        try {
                            runScenario(token, hostel, joined, cycleDay, pattern);
                        } catch (AssertionError failure) {
                            failures.incrementAndGet();
                            System.out.println("FAILED " + joined + " cycle=" + cycleDay + " " + pattern + " -> " + failure.getMessage());
                        }
                    }
                }
            }
        }
        System.out.println("scenarios run: " + scenarios.get() + ", failures: " + failures.get());
        assertThat(scenarios.get()).as("the matrix covers a real spread").isGreaterThanOrEqualTo(1000);
        assertThat(failures.get()).as("no scenario may break the money invariants").isZero();
    }

    private void runScenario(String token, UUID hostel, LocalDate joined, int cycleDay, String pattern) {
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Matrix " + joined + " " + cycleDay + " " + pattern);
        body.put("phoneNumber", uniquePhone("97"));
        body.put("joinedOn", joined.toString());
        body.put("billingMethod", cycleDay == 1 ? "FIRST_OF_MONTH" : "CUSTOM_DAY");
        if (cycleDay != 1) body.put("cycleDay", cycleDay);
        body.put("monthlyRent", 5500);
        body.put("dailyRate", 300);

        Res created = post("/api/v1/residents", body, token, hostel);
        assertThat(created.status).as("check-in %s cycle=%d", joined, cycleDay).isEqualTo(201);
        UUID residentId = UUID.fromString((String) created.body.get("id"));

        Map<String, Object> d = get("/api/v1/residents/" + residentId, token, hostel).body;
        BigDecimal rent = dec(d.get("totalRent"));
        BigDecimal due = dec(d.get("amountDue"));
        BigDecimal paid = dec(d.get("totalPaid"));

        assertThat(rent).as("rent is charged from the join date").isGreaterThan(BigDecimal.ZERO);
        assertThat(due).as("nothing due before payment").isEqualByComparingTo(rent);
        assertThat(paid).isEqualByComparingTo("0");
        assertThat(dec(d.get("rentCredit"))).isEqualByComparingTo("0");
        assertThat(d.get("nextDueDate")).as("an unpaid balance always has a date").isNotNull();

        switch (pattern) {
            case "partial" -> {
                BigDecimal half = due.divide(BigDecimal.valueOf(2), 2, java.math.RoundingMode.HALF_UP);
                assertThat(recordPayment(token, hostel, residentId, half.doubleValue()).is2xx()).isTrue();
                Map<String, Object> after = get("/api/v1/residents/" + residentId, token, hostel).body;
                assertThat(dec(after.get("amountDue"))).isEqualByComparingTo(due.subtract(half));
                assertThat(dec(after.get("rentCredit"))).isEqualByComparingTo("0");
            }
            case "exact" -> {
                assertThat(recordPayment(token, hostel, residentId, due.doubleValue()).is2xx()).isTrue();
                Map<String, Object> after = get("/api/v1/residents/" + residentId, token, hostel).body;
                assertThat(dec(after.get("amountDue"))).as("settled").isEqualByComparingTo("0");
                assertThat(dec(after.get("rentCredit"))).isEqualByComparingTo("0");
                assertThat(after.get("nextDueDate")).as("nothing outstanding means no date").isNull();
            }
            case "over" -> {
                BigDecimal extra = new BigDecimal("250.00");
                assertThat(recordPayment(token, hostel, residentId, due.add(extra).doubleValue()).is2xx()).isTrue();
                Map<String, Object> after = get("/api/v1/residents/" + residentId, token, hostel).body;
                assertThat(dec(after.get("amountDue"))).as("nothing due after overpaying").isEqualByComparingTo("0");
                assertThat(dec(after.get("rentCredit"))).as("the excess is credit").isEqualByComparingTo(extra);
            }
            default -> { }
        }
    }

    private static BigDecimal dec(Object v) {
        return v == null ? BigDecimal.ZERO : new BigDecimal(v.toString());
    }
}
