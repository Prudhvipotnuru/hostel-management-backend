package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every combination a checkout can meet: how the resident is billed (joining
 * date, first of the month, a custom cycle day, a daily stay), how long he has
 * been in, what he paid, whether the checkout is today or earlier, whether the
 * unused rent is kept or refunded, and what the deposit does.
 *
 * <p>Asserts the same rules for every one: nothing is charged after the day he
 * left, nothing is zero or negative, the balance never reads as both owed and
 * credit, a resident who paid ahead walks away at zero, the deposit never goes
 * below zero, and the bed is free.
 */
class CheckoutMatrixTest extends ApiTestSupport {

    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Kolkata"));
    private static final String[] MODES = {"JOINING", "FIRST", "CUSTOM26", "CUSTOM31", "DAILY"};
    private static final int[] JOINED_AGO = {0, 2, 5, 9, 15, 22, 30};
    private static final String[] PAYS = {"none", "half", "exact", "advance"};
    private static final int[] CHECKOUT_AGO = {0, 2};
    private static final String[] UNUSED = {"KEEP", "REFUND"};
    private static final String[] DEPOSIT = {"none", "dues", "deduct"};

    @Autowired
    JdbcTemplate jdbc;

    private static final AtomicInteger checked = new AtomicInteger();
    private static final AtomicInteger skipped = new AtomicInteger();

    @Test
    @DisplayName("every combination of billing, tenure, payment, date, unused rent and deposit checks out right")
    void matrix() {
        String token = provisionOwner("checkoutmatrix-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 6000);
        UUID room = createRoom(token, hostel, "CM-1", 1);
        UUID bed = beds(token, hostel).stream()
                .filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        UUID ownerId = UUID.fromString(String.valueOf(get("/api/v1/auth/me", token, null).body.get("id")));
        jdbc.update("INSERT INTO owner_features (owner_id, feature_key, note) VALUES (?, ?, ?)",
                ownerId, "SECURITY_DEPOSITS", "matrix");

        AtomicInteger scenarios = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();

        for (String mode : MODES) {
            for (int joinedAgo : JOINED_AGO) {
                for (String pay : PAYS) {
                    for (int checkoutAgo : CHECKOUT_AGO) {
                        for (String unused : UNUSED) {
                            for (String deposit : DEPOSIT) {
                                scenarios.incrementAndGet();
                                try {
                                    runScenario(token, hostel, bed, mode, joinedAgo, pay, checkoutAgo, unused, deposit);
                                } catch (AssertionError failure) {
                                    failures.incrementAndGet();
                                    System.out.println("FAILED " + mode + " joined=" + joinedAgo + " pay=" + pay
                                            + " checkout=" + checkoutAgo + " " + unused + " deposit=" + deposit
                                            + " -> " + failure.getMessage());
                                }
                            }
                        }
                    }
                }
            }
        }
        System.out.println("checkout scenarios run: " + scenarios.get() + ", checked: " + checked.get()
                + ", skipped: " + skipped.get() + ", failures: " + failures.get());
        assertThat(checked.get()).as("a real spread was actually checked").isGreaterThanOrEqualTo(1000);
        assertThat(failures.get()).as("no combination may break the checkout").isZero();
    }

    private void runScenario(String token, UUID hostel, UUID bed, String mode, int joinedAgo, String pay,
                             int checkoutAgo, String unused, String deposit) {
        LocalDate joined = TODAY.minusDays(joinedAgo);
        LocalDate checkoutOn = TODAY.minusDays(checkoutAgo);
        if (checkoutOn.isBefore(joined)) {
            skipped.incrementAndGet();
            return;
        }

        Map<String, Object> body = new HashMap<>();
        body.put("fullName", "CM " + mode + " " + joinedAgo + " " + pay);
        body.put("phoneNumber", uniquePhone("92"));
        body.put("joinedOn", joined.toString());
        body.put("bedId", bed.toString());
        if ("DAILY".equals(mode)) {
            body.put("billingMethod", "JOINING_DATE");
            body.put("billingMode", "DAILY");
            body.put("stayDays", 6);
            body.put("dailyRate", 300);
        } else {
            switch (mode) {
                case "JOINING" -> body.put("billingMethod", "JOINING_DATE");
                case "FIRST" -> body.put("billingMethod", "FIRST_OF_MONTH");
                case "CUSTOM26" -> {
                    body.put("billingMethod", "CUSTOM_DAY");
                    body.put("cycleDay", 26);
                }
                default -> {
                    body.put("billingMethod", "CUSTOM_DAY");
                    body.put("cycleDay", 31);
                }
            }
            body.put("monthlyRent", 6000);
        }

        Res created = post("/api/v1/residents", body, token, hostel);
        assertThat(created.status).as("check-in: %s", created.body).isEqualTo(201);
        UUID resident = UUID.fromString(String.valueOf(created.body.get("id")));

        Map<String, Object> profile = get("/api/v1/residents/" + resident, token, hostel).body;
        BigDecimal rentAtCheckIn = dec(profile.get("totalRent"));

        if (!"none".equals(pay) && rentAtCheckIn.signum() > 0) {
            BigDecimal amount = switch (pay) {
                case "half" -> rentAtCheckIn.divide(BigDecimal.valueOf(2), 2, java.math.RoundingMode.HALF_UP);
                case "exact" -> rentAtCheckIn;
                // a daily stay that runs past the booked days owes more than
                // was billed at check-in: pay ahead of the whole stay
                default -> rentAtCheckIn.add(new BigDecimal("2000"))
                        .add("DAILY".equals(mode) ? new BigDecimal(300L * (joinedAgo + 2)) : BigDecimal.ZERO);
            };
            Res paid = post("/api/v1/payments", Map.of("residentId", resident.toString(),
                    "amount", amount.doubleValue(), "paymentDate", TODAY.toString(), "method", "UPI"), token, hostel);
            assertThat(paid.status).as("payment: %s", paid.body).isEqualTo(201);
        }

        if (!"none".equals(deposit)) {
            Res collected = post("/api/v1/residents/" + resident + "/deposit-transactions",
                    Map.of("transactionType", "COLLECTION", "amount", 1000,
                            "transactionDate", joined.toString()), token, hostel);
            assertThat(collected.status).as("deposit: %s", collected.body).isEqualTo(201);
        }

        Map<String, Object> preview = get("/api/v1/residents/" + resident + "/checkout-preview?on=" + checkoutOn,
                token, hostel).body;
        assertThat(preview.get("amountDue")).as("the preview answered").isNotNull();

        Map<String, Object> checkout = new HashMap<>();
        checkout.put("checkedOutOn", checkoutOn.toString());
        checkout.put("unusedRent", unused);
        checkout.put("refundMethod", "CASH");
        if ("REFUND".equals(unused)) checkout.put("refundAmount", preview.get("unusedRent"));
        checkout.put("useDepositForDues", "dues".equals(deposit));
        checkout.put("deductAmount", "deduct".equals(deposit) ? 500 : 0);

        Res done = post("/api/v1/residents/" + resident + "/checkouts", checkout, token, hostel);
        assertThat(done.status).as("checkout: %s", done.body).isEqualTo(200);

        Map<String, Object> after = get("/api/v1/residents/" + resident, token, hostel).body;
        BigDecimal rent = dec(after.get("totalRent"));
        BigDecimal paid = dec(after.get("totalPaid"));
        BigDecimal due = dec(after.get("amountDue"));
        BigDecimal credit = dec(after.get("rentCredit"));

        assertThat(after.get("status")).isEqualTo("CHECKED_OUT");
        assertThat(due).as("nothing negative owed").isGreaterThanOrEqualTo(BigDecimal.ZERO);
        assertThat(credit).as("no negative credit").isGreaterThanOrEqualTo(BigDecimal.ZERO);
        assertThat(due.signum() > 0 && credit.signum() > 0)
                .as("never owed and in credit at once (due %s credit %s)", due, credit).isFalse();

        // nothing is charged for a day after he left
        List<Map<String, Object>> records = getList("/api/v1/rent-records", token, hostel).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId"))))
                .toList();
        for (Map<String, Object> r : records) {
            String start = String.valueOf(r.get("periodStart"));
            String type = String.valueOf(r.get("recordType"));
            if (!"OPENING_BALANCE".equals(type) && !"ADJUSTMENT".equals(type)) {
                assertThat(start.compareTo(checkoutOn.toString()))
                        .as("no charge starting on or after %s (%s)", checkoutOn, start).isLessThan(0);
            }
            assertThat(dec(r.get("amount"))).as("amount of %s", start).isGreaterThan(BigDecimal.ZERO);
        }

        // paid ahead: keeping or refunding the unused rent both close the account
        if ("advance".equals(pay)) {
            assertThat(due).as("nothing left owed after paying ahead").isEqualByComparingTo("0");
            assertThat(credit).as("no credit left hanging").isEqualByComparingTo("0");
        }
        if ("none".equals(pay)) {
            assertThat(credit).as("never paid, so no credit").isEqualByComparingTo("0");
        }

        // the deposit never goes below zero and never grows
        BigDecimal held = jdbc.queryForObject("""
                SELECT COALESCE(sum(CASE transaction_type WHEN 'COLLECTION' THEN amount ELSE -amount END), 0)
                FROM security_deposit_transactions WHERE resident_id = ? AND hostel_id = ?
                """, BigDecimal.class, resident, hostel);
        assertThat(held).as("deposit held").isGreaterThanOrEqualTo(BigDecimal.ZERO);
        assertThat(held).as("deposit cannot grow at checkout").isLessThanOrEqualTo(new BigDecimal("1000"));

        // the bed is free again
        assertThat(beds(token, hostel)).anySatisfy(b -> {
            if (bed.toString().equals(String.valueOf(b.get("id")))) {
                assertThat(b.get("residentId")).as("bed released").isNull();
            }
        });
        checked.incrementAndGet();
    }

    private BigDecimal dec(Object value) {
        return new BigDecimal(String.valueOf(value));
    }
}
