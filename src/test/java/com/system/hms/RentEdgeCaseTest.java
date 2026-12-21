package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Rent maths across the awkward dates: month ends, the 31st in short months,
 * a leap day, and a cycle day that does not exist in every month.
 *
 * <p>These assert invariants rather than hand-computed amounts, so they hold for
 * every combination and catch an off-by-one in period generation:
 * periods must be contiguous, and the money must always add up.
 */
class RentEdgeCaseTest extends ApiTestSupport {

    private record Case(String token, UUID hostel, UUID resident) {}

    private Case residentJoinedOn(String joinedOn, int cycleDay, double monthlyRent, double dailyRate) {
        String token = provisionOwner("edge-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5000);
        createRoom(token, hostel, "E-1", 2);
        Object bed = beds(token, hostel).get(0).get("id");

        var body = new java.util.HashMap<String, Object>();
        body.put("fullName", "Edge Case");
        body.put("phoneNumber", uniquePhone("93"));
        body.put("joinedOn", joinedOn);
        body.put("billingMethod", cycleDay == 1 ? "FIRST_OF_MONTH" : "CUSTOM_DAY");
        body.put("cycleDay", cycleDay);
        body.put("monthlyRent", monthlyRent);
        body.put("dailyRate", dailyRate);
        body.put("bedId", bed);
        Res created = post("/api/v1/residents", body, token, hostel);
        assertThat(created.status).as("check-in -> %s", created).isEqualTo(201);
        return new Case(token, hostel, UUID.fromString((String) created.body.get("id")));
    }

    private List<Map<String, Object>> records(Case c) {
        return getList("/api/v1/rent-records", c.token(), c.hostel());
    }

    /**
     * /rent-records serialises dates as ISO timestamps while /residents returns
     * plain dates, so accept both here. The inconsistency is noted for the
     * typed-response pass.
     */
    private static LocalDate date(Object value) {
        if (value instanceof java.sql.Date sql) return sql.toLocalDate();
        String text = value.toString();
        return LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text);
    }

    private static BigDecimal dec(Object value) {
        return value == null ? BigDecimal.ZERO : new BigDecimal(value.toString());
    }

    @ParameterizedTest(name = "joined {0} on cycle day {1}")
    @CsvSource({
            // month ends and the 31st in short months
            "2026-01-31, 31", "2026-01-30, 31", "2026-01-31, 30", "2026-02-28, 31",
            "2026-02-27, 31", "2026-02-28, 28", "2026-03-01, 31", "2026-04-30, 31",
            "2026-04-15, 31", "2026-05-31, 31", "2026-12-31, 31", "2026-01-01, 1",
            // leap day
            "2028-02-29, 31", "2028-02-29, 29", "2028-02-28, 31"
    })
    @DisplayName("periods are contiguous and the money always adds up")
    void invariantsHold(String joinedOn, int cycleDay) {
        Case c = residentJoinedOn(joinedOn, cycleDay, 5000, 300);

        List<Map<String, Object>> rows = records(c);
        assertThat(rows).as("at least one rent record is created at check-in").isNotEmpty();

        // 1. periods are ordered, non-empty and contiguous
        List<Map<String, Object>> ordered = new ArrayList<>(rows);
        ordered.sort((a, b) -> date(a.get("periodStart")).compareTo(date(b.get("periodStart"))));
        for (int i = 0; i < ordered.size(); i++) {
            LocalDate start = date(ordered.get(i).get("periodStart"));
            LocalDate end = date(ordered.get(i).get("periodEnd"));
            assertThat(end).as("period %d ends after it starts (%s..%s)", i, start, end).isAfter(start);
            assertThat(dec(ordered.get(i).get("amount")))
                    .as("period %d has a non-negative amount", i).isGreaterThanOrEqualTo(BigDecimal.ZERO);
            if (i > 0) {
                LocalDate previousEnd = date(ordered.get(i - 1).get("periodEnd"));
                assertThat(start)
                        .as("period %d starts where %d ended (no gap, no overlap)", i, i - 1)
                        .isEqualTo(previousEnd);
            }
        }

        // 2. the sum of the records equals what the profile reports
        Map<String, Object> detail = get("/api/v1/residents/" + c.resident(), c.token(), c.hostel()).body;
        BigDecimal totalRent = dec(detail.get("totalRent"));
        BigDecimal sum = ordered.stream().map(r -> dec(r.get("amount")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(totalRent).as("totalRent equals the sum of records").isEqualByComparingTo(sum);
        assertThat(totalRent).as("rent is charged").isGreaterThan(BigDecimal.ZERO);

        // 3. nothing is due before anything is paid, and there is no credit yet
        assertThat(dec(detail.get("totalPaid"))).isEqualByComparingTo("0");
        assertThat(dec(detail.get("amountDue"))).as("full amount due").isEqualByComparingTo(totalRent);
        assertThat(dec(detail.get("rentCredit"))).isEqualByComparingTo("0");
        assertThat(detail.get("nextDueDate")).as("a next due date is known").isNotNull();
    }


    @ParameterizedTest(name = "date format on cycle day {0}")
    @CsvSource({"1", "15", "31"})
    @DisplayName("dates come back as plain dates, and every record carries a status")
    void datesAndStatusAreConsistent(int cycleDay) {
        Case c = residentJoinedOn("2026-01-31", cycleDay, 5000, 300);

        // the raw JSON, not the parsed map: this is what a client receives
        String raw = getRawBody("/api/v1/rent-records", c.token(), c.hostel());
        assertThat(raw)
                .as("dates must not be serialised as timestamps")
                .doesNotContain("T00:00:00")
                .containsPattern("\"periodStart\":\"\\d{4}-\\d{2}-\\d{2}\"")
                .containsPattern("\"dueDate\":\"\\d{4}-\\d{2}-\\d{2}\"");

        List<Map<String, Object>> rows = records(c);
        assertThat(rows).isNotEmpty();
        for (Map<String, Object> row : rows) {
            assertThat(String.valueOf(row.get("status")))
                    .as("status is one of the known values")
                    .isIn("PAID", "OVERDUE", "DUE", "UPCOMING");
            assertThat(row.get("residentName")).as("the resident is named on every record").isNotNull();
        }
    }

    @ParameterizedTest(name = "payments on cycle day {0}")
    @CsvSource({"1", "15", "28", "30", "31"})
    @DisplayName("partial payment, full payment and overpayment behave")
    void paymentProgression(int cycleDay) {
        Case c = residentJoinedOn("2026-03-10", cycleDay, 5000, 300);
        Map<String, Object> detail = get("/api/v1/residents/" + c.resident(), c.token(), c.hostel()).body;
        BigDecimal totalRent = dec(detail.get("totalRent"));

        BigDecimal partial = totalRent.divide(BigDecimal.valueOf(2), 2, java.math.RoundingMode.HALF_UP);
        assertThat(recordPayment(c.token(), c.hostel(), c.resident(), partial.doubleValue()).is2xx()).isTrue();

        Map<String, Object> afterPartial = get("/api/v1/residents/" + c.resident(), c.token(), c.hostel()).body;
        assertThat(dec(afterPartial.get("amountDue")))
                .as("half paid leaves half due").isEqualByComparingTo(totalRent.subtract(partial));
        assertThat(dec(afterPartial.get("rentCredit"))).isEqualByComparingTo("0");

        BigDecimal rest = totalRent.subtract(partial);
        assertThat(recordPayment(c.token(), c.hostel(), c.resident(), rest.doubleValue()).is2xx()).isTrue();

        Map<String, Object> settled = get("/api/v1/residents/" + c.resident(), c.token(), c.hostel()).body;
        assertThat(dec(settled.get("amountDue"))).as("settled").isEqualByComparingTo("0");
        assertThat(dec(settled.get("rentCredit"))).as("no credit when exact").isEqualByComparingTo("0");

        assertThat(recordPayment(c.token(), c.hostel(), c.resident(), 250).is2xx()).isTrue();
        Map<String, Object> overpaid = get("/api/v1/residents/" + c.resident(), c.token(), c.hostel()).body;
        assertThat(dec(overpaid.get("amountDue"))).as("nothing due after overpaying").isEqualByComparingTo("0");
        assertThat(dec(overpaid.get("rentCredit"))).as("the excess becomes credit").isEqualByComparingTo("250");
    }
}
