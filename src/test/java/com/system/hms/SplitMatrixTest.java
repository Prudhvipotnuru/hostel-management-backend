package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every combination that decides what a rent change does to the bills: the
 * cycle day, how long the resident has been in, the new rent, whether the
 * change waits for the cycle or starts today, whether the owner set a per-day
 * rate, and a monthly or a daily stay.
 *
 * <p>Asserts the same invariants for every combination: nothing is charged
 * twice or zero, the periods stay contiguous, the new rent reaches the next
 * cycle, and a split's second half is the new per-day rate times its days.
 */
class SplitMatrixTest extends ApiTestSupport {

    private static final int[] CYCLE_DAYS = {1, 15, 28, 31};
    private static final int[] JOINED_AGO = {0, 1, 2, 4, 7, 10, 13, 18, 22, 26, 30, 40};
    private static final int[] NEW_RENTS = {5400, 6000, 7200};
    private static final String[] CHANGES = {"SPLIT", "NEXT_CYCLE"};
    private static final boolean[] OVERRIDES = {false, true};
    private static final boolean[] MODES = {false, true};

    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Kolkata"));

    private static final AtomicInteger splitChecks = new AtomicInteger();
    private static final AtomicInteger nextCycleChecks = new AtomicInteger();
    private static final AtomicInteger untouchedChecks = new AtomicInteger();
    private static final AtomicInteger contiguousChecks = new AtomicInteger();

    @Test
    @DisplayName("every combination of cycle, tenure, rent change and mode keeps the bills right")
    void matrix() {
        String token = provisionOwner("splitmatrix-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 6000);
        UUID room = createRoom(token, hostel, "SM-1", 1);
        List<Map<String, Object>> beds = beds(token, hostel);
        UUID bed = beds.stream().filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();

        AtomicInteger scenarios = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();

        for (int cycleDay : CYCLE_DAYS) {
            for (int joinedAgo : JOINED_AGO) {
                for (int newRent : NEW_RENTS) {
                    for (String change : CHANGES) {
                        for (boolean override : OVERRIDES) {
                            for (boolean daily : MODES) {
                                scenarios.incrementAndGet();
                                try {
                                    runScenario(token, hostel, room, bed, cycleDay, joinedAgo, newRent, change, override, daily);
                                } catch (AssertionError failure) {
                                    failures.incrementAndGet();
                                    System.out.println("FAILED cycle=" + cycleDay + " joinedAgo=" + joinedAgo
                                            + " rent=" + newRent + " " + change + " override=" + override
                                            + " daily=" + daily + " -> " + failure.getMessage());
                                }
                            }
                        }
                    }
                }
            }
        }
        System.out.println("split scenarios run: " + scenarios.get() + ", failures: " + failures.get()
                + " | split halves checked: " + splitChecks.get()
                + ", next cycles: " + nextCycleChecks.get()
                + ", untouched running periods: " + untouchedChecks.get()
                + ", contiguity: " + contiguousChecks.get());
        assertThat(splitChecks.get()).as("the split rule was really exercised").isGreaterThan(100);
        assertThat(nextCycleChecks.get()).as("the next cycle rule was really exercised").isGreaterThan(100);
        assertThat(scenarios.get()).as("a real spread of combinations").isGreaterThanOrEqualTo(1000);
        assertThat(failures.get()).as("no combination may break the bills").isZero();
    }

    private void runScenario(String token, UUID hostel, UUID room, UUID bed, int cycleDay, int joinedAgo,
                             int newRent, String change, boolean override, boolean daily) {
        LocalDate joined = TODAY.minusDays(joinedAgo);
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "Split " + cycleDay + "/" + joinedAgo + "/" + newRent + "/" + change);
        body.put("phoneNumber", uniquePhone("96"));
        body.put("joinedOn", joined.toString());
        body.put("billingMethod", cycleDay == 1 ? "FIRST_OF_MONTH" : "CUSTOM_DAY");
        if (cycleDay != 1) body.put("cycleDay", cycleDay);
        body.put("bedId", bed.toString());
        if (daily) {
            body.put("billingMode", "DAILY");
            body.put("stayDays", 6);
            body.put("dailyRate", 300);
        } else {
            body.put("monthlyRent", 6000);
        }

        Res created = post("/api/v1/residents", body, token, hostel);
        assertThat(created.status).as("check-in: %s", created.body).isEqualTo(201);
        UUID resident = UUID.fromString((String) created.body.get("id"));

        try {
            List<Map<String, Object>> before = recordsOf(token, hostel, resident);

            Map<String, Object> rates = new HashMap<>();
            if (daily) {
                rates.put("dailyRate", 350);
            } else {
                rates.put("monthlyRent", newRent);
                if (override) rates.put("prorationRate", newRent / 30);
            }
            rates.put("applyToResidents", true);
            rates.put("rentChange", change);
            Res applied = patch("/api/v1/rooms/" + room + "/rates", rates, token, hostel);
            assertThat(applied.status).as("rates: %s", applied.body).isEqualTo(200);

            List<Map<String, Object>> after = recordsOf(token, hostel, resident);

            // 1. nothing is charged zero or negative
            for (Map<String, Object> r : after) {
                assertThat(dec(r.get("amount")))
                        .as("amount of %s %s", r.get("periodStart"), r.get("periodEnd"))
                        .isGreaterThan(BigDecimal.ZERO);
            }

            // 2. the periods stay contiguous, in order, with no gap or overlap
            List<Map<String, Object>> ordered = new ArrayList<>(after);
            ordered.sort(Comparator.comparing(r -> String.valueOf(r.get("periodStart"))));
            for (int i = 1; i < ordered.size(); i++) {
                contiguousChecks.incrementAndGet();
                assertThat(String.valueOf(ordered.get(i).get("periodStart")))
                        .as("period %d starts where %d ends", i, i - 1)
                        .isEqualTo(String.valueOf(ordered.get(i - 1).get("periodEnd")));
            }

            // 3. the next whole cycle carries the new rent
            for (Map<String, Object> r : after) {
                String start = String.valueOf(r.get("periodStart"));
                boolean wholeCycle = "CYCLE_RENT".equals(String.valueOf(r.get("recordType")))
                        && start.compareTo(TODAY.toString()) > 0
                        && start.substring(8).equals(String.format("%02d", Math.min(cycleDay, 28)))
                        && daily == false;
                if (wholeCycle) {
                    nextCycleChecks.incrementAndGet();
                    assertThat(dec(r.get("amount"))).as("next cycle from %s", start).isEqualByComparingTo(String.valueOf(newRent));
                }
            }

            // 4. the split: today onwards is the new per-day rate times its days
            if (!daily && "SPLIT".equals(change)) {
                List<Map<String, Object>> covering = new ArrayList<>();
                for (Map<String, Object> r : after) {
                    String s = String.valueOf(r.get("periodStart"));
                    String e = String.valueOf(r.get("periodEnd"));
                    if (s.compareTo(TODAY.toString()) <= 0 && e.compareTo(TODAY.toString()) >= 0) covering.add(r);
                }
                BigDecimal newRate = BigDecimal.valueOf(override ? newRent / 30 : newRent)
                        .divide(BigDecimal.valueOf(override ? 1 : 30), 4, RoundingMode.HALF_UP);
                for (Map<String, Object> r : covering) {
                    if (String.valueOf(r.get("periodStart")).equals(TODAY.toString())) {
                        splitChecks.incrementAndGet();
                        long days = java.time.temporal.ChronoUnit.DAYS.between(TODAY,
                                LocalDate.parse(String.valueOf(r.get("periodEnd"))));
                        BigDecimal expected = newRate.multiply(BigDecimal.valueOf(days))
                                .setScale(2, RoundingMode.HALF_UP);
                        // a whole cycle re-rated from its first day costs exactly the
                        // monthly rent, not 30 days' worth of a 31-day month
                        if (days >= 28 && "CYCLE_RENT".equals(String.valueOf(r.get("recordType")))) {
                            expected = BigDecimal.valueOf(newRent).setScale(2, RoundingMode.HALF_UP);
                        }
                        assertThat(dec(r.get("amount")))
                                .as("today onwards: %d days at %s | records %s", days, newRate, after.stream().map(x -> x.get("periodStart") + "->" + x.get("periodEnd") + " " + x.get("amount") + " " + x.get("recordType")).toList())
                                .isEqualByComparingTo(expected);
                    }
                }
            }

            // 5. a next-cycle change leaves the running period exactly as billed
            if ("NEXT_CYCLE".equals(change) && !daily) {
                for (Map<String, Object> b : before) {
                    String s = String.valueOf(b.get("periodStart"));
                    String e = String.valueOf(b.get("periodEnd"));
                    if (s.compareTo(TODAY.toString()) <= 0 && TODAY.toString().compareTo(e) < 0) {
                        for (Map<String, Object> a : after) {
                            if (String.valueOf(a.get("periodStart")).equals(s)
                                    && String.valueOf(a.get("periodEnd")).equals(e)) {
                                untouchedChecks.incrementAndGet();
                                assertThat(dec(a.get("amount"))).as("running period untouched")
                                        .isEqualByComparingTo(dec(b.get("amount")));
                            }
                        }
                    }
                }
            }

            // 6. the terms carry the new rent, and a daily stay stays daily
            Map<String, Object> profile = get("/api/v1/residents/" + resident, token, hostel).body;
            if (daily) {
                assertThat(profile.get("billingMode")).isEqualTo("DAILY");
                assertThat(dec(profile.get("dailyRate"))).isEqualByComparingTo("350");
            } else {
                assertThat(dec(profile.get("monthlyRent"))).isEqualByComparingTo(String.valueOf(newRent));
                assertThat(profile.get("billingMode")).isEqualTo("MONTHLY");
            }
        } finally {
            // free the bed for the next scenario
            post("/api/v1/residents/" + resident + "/checkouts",
                    Map.of("checkedOutOn", TODAY.toString()), token, hostel);
        }
    }

    private BigDecimal dec(Object value) {
        return new BigDecimal(String.valueOf(value));
    }

    private List<Map<String, Object>> recordsOf(String token, UUID hostel, UUID resident) {
        return getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .filter(r -> !"OPENING_BALANCE".equals(String.valueOf(r.get("recordType"))))
                .toList();
    }
}
