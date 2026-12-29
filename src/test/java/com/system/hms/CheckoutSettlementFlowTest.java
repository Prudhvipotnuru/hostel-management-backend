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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What happens to the money when a resident leaves: the rent for the days he
 * stayed, the rent he already paid for days he will not stay, and the deposit.
 */
class CheckoutSettlementFlowTest extends ApiTestSupport {

    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Kolkata"));

    @Autowired
    JdbcTemplate jdbc;

    private UUID ownerId(String token) {
        Map<String, Object> me = get("/api/v1/auth/me", token, null).body;
        return UUID.fromString(me.get("id").toString());
    }

    private record Setup(String token, UUID hostel, UUID room, UUID bed) {}

    private Setup setup(String tag, boolean deposits) {
        String token = provisionOwner(tag + "-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 6000);
        UUID room = createRoom(token, hostel, "C-" + tag, 1);
        UUID bed = beds(token, hostel).stream()
                .filter(b -> room.toString().equals(String.valueOf(b.get("roomId"))))
                .map(b -> UUID.fromString(b.get("id").toString())).findFirst().orElseThrow();
        if (deposits) {
            jdbc.update("INSERT INTO owner_features (owner_id, feature_key, note) VALUES (?, ?, ?)",
                    ownerId(token), "SECURITY_DEPOSITS", "test");
        }
        return new Setup(token, hostel, room, bed);
    }

    private UUID checkIn(Setup s, String name, int joinedDaysAgo, Map<String, Object> extra) {
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", name);
        body.put("phoneNumber", uniquePhone("93"));
        body.put("joinedOn", TODAY.minusDays(joinedDaysAgo).toString());
        body.put("billingMethod", "JOINING_DATE");
        body.put("monthlyRent", 6000);
        body.put("bedId", s.bed().toString());
        if (extra != null) body.putAll(extra);
        Res res = post("/api/v1/residents", body, s.token(), s.hostel());
        assertThat(res.status).as("check-in: %s", res.body).isEqualTo(201);
        return UUID.fromString(String.valueOf(res.body.get("id")));
    }

    private Map<String, Object> checkout(Setup s, UUID resident, Map<String, Object> body) {
        Res res = post("/api/v1/residents/" + resident + "/checkouts", body, s.token(), s.hostel());
        assertThat(res.status).as("checkout: %s", res.body).isEqualTo(200);
        return res.body;
    }

    private BigDecimal dec(Object value) {
        return new BigDecimal(String.valueOf(value));
    }

    private BigDecimal sum(String sql, UUID resident, UUID hostel) {
        return jdbc.queryForObject(sql, BigDecimal.class, resident, hostel);
    }

    private BigDecimal rent(UUID resident, UUID hostel) {
        return sum("SELECT COALESCE(sum(amount), 0) FROM rent_records WHERE resident_id = ? AND hostel_id = ?", resident, hostel);
    }

    private BigDecimal paid(UUID resident, UUID hostel) {
        return sum("SELECT COALESCE(sum(amount), 0) FROM rent_payments WHERE resident_id = ? AND hostel_id = ?", resident, hostel);
    }

    private BigDecimal deposit(UUID resident, UUID hostel) {
        return jdbc.queryForObject("""
                SELECT COALESCE(sum(CASE transaction_type WHEN 'COLLECTION' THEN amount ELSE -amount END), 0)
                FROM security_deposit_transactions WHERE resident_id = ? AND hostel_id = ?
                """, BigDecimal.class, resident, hostel);
    }

    private void pay(Setup s, UUID resident, double amount) {
        Res res = post("/api/v1/payments", Map.of("residentId", resident.toString(), "amount", amount,
                "paymentDate", TODAY.toString(), "method", "UPI"), s.token(), s.hostel());
        assertThat(res.status).as("payment: %s", res.body).isEqualTo(201);
    }

    @Test
    @DisplayName("unused rent is kept as a charge by default, and the account closes at zero")
    void unusedRentKept() {
        Setup s = setup("keep", false);
        UUID resident = checkIn(s, "Kept", 9, null);
        pay(s, resident, 6000);

        Map<String, Object> out = checkout(s, resident, Map.of("checkedOutOn", TODAY.toString()));

        // 9 days of 6000/30 = 1800 charged, 6000 paid, 4200 kept
        assertThat(rent(resident, s.hostel())).isEqualByComparingTo("6000");
        assertThat(paid(resident, s.hostel())).isEqualByComparingTo("6000");
        assertThat(dec(((Map<?, ?>) out.get("settlement")).get("retainedUnusedRent"))).isEqualByComparingTo("4200");

        List<Map<String, Object>> records = getList("/api/v1/rent-records", s.token(), s.hostel()).stream()
                .filter(r -> resident.toString().equals(String.valueOf(r.get("residentId")))).toList();
        assertThat(records).anySatisfy(r -> {
            assertThat(r.get("recordType")).isEqualTo("ADJUSTMENT");
            assertThat(r.get("kind")).isEqualTo("UNUSED_RENT_RETAINED");
            assertThat(dec(r.get("amount"))).isEqualByComparingTo("4200");
        });
        assertThat(records).anySatisfy(r -> assertThat(dec(r.get("amount"))).isEqualByComparingTo("1800"));
    }

    @Test
    @DisplayName("unused rent can be refunded in full, and the account closes at zero")
    void unusedRentRefunded() {
        Setup s = setup("refund", false);
        UUID resident = checkIn(s, "Refunded", 9, null);
        pay(s, resident, 6000);

        checkout(s, resident, Map.of("checkedOutOn", TODAY.toString(),
                "unusedRent", "REFUND", "refundMethod", "UPI"));

        assertThat(rent(resident, s.hostel())).isEqualByComparingTo("1800");
        assertThat(paid(resident, s.hostel())).as("6000 in, 4200 back").isEqualByComparingTo("1800");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM rent_payments WHERE resident_id = ? AND hostel_id = ? AND amount < 0
                """, Integer.class, resident, s.hostel())).isEqualTo(1);
    }

    @Test
    @DisplayName("a part refund leaves the rest as a retained charge")
    void partRefund() {
        Setup s = setup("part", false);
        UUID resident = checkIn(s, "Part", 9, null);
        pay(s, resident, 6000);

        checkout(s, resident, Map.of("checkedOutOn", TODAY.toString(),
                "unusedRent", "REFUND", "refundAmount", 2000, "refundMethod", "CASH"));

        assertThat(rent(resident, s.hostel())).as("1800 + 2200 retained").isEqualByComparingTo("4000");
        assertThat(paid(resident, s.hostel())).as("6000 - 2000 refunded").isEqualByComparingTo("4000");
    }

    @Test
    @DisplayName("the deposit clears the dues when asked, and the rest stays refundable")
    void depositClearsDues() {
        Setup s = setup("dep", true);
        UUID resident = checkIn(s, "Deposit", 9, null);
        post("/api/v1/residents/" + resident + "/deposit-transactions", Map.of("transactionType", "COLLECTION",
                "amount", 5000, "transactionDate", TODAY.minusDays(9).toString()), s.token(), s.hostel());

        Map<String, Object> out = checkout(s, resident, Map.of("checkedOutOn", TODAY.toString(),
                "useDepositForDues", true));

        // 1800 owed, deposit 5000: 1800 used, 3200 refundable
        assertThat(rent(resident, s.hostel())).isEqualByComparingTo("1800");
        assertThat(paid(resident, s.hostel())).as("a DEPOSIT payment clears the rent").isEqualByComparingTo("1800");
        Map<?, ?> dep = (Map<?, ?>) out.get("deposit");
        assertThat(dec(dep.get("usedForDues"))).isEqualByComparingTo("1800");
        assertThat(dec(dep.get("refundable"))).isEqualByComparingTo("3200");
        assertThat(deposit(resident, s.hostel())).isEqualByComparingTo("3200");
    }

    @Test
    @DisplayName("a deduction for damages comes off the deposit")
    void depositDeduction() {
        Setup s = setup("dmg", true);
        UUID resident = checkIn(s, "Damages", 9, null);
        post("/api/v1/residents/" + resident + "/deposit-transactions", Map.of("transactionType", "COLLECTION",
                "amount", 5000, "transactionDate", TODAY.minusDays(9).toString()), s.token(), s.hostel());

        Map<String, Object> out = checkout(s, resident, Map.of("checkedOutOn", TODAY.toString(),
                "deductAmount", 800, "deductReason", "Broken fan"));

        Map<?, ?> dep = (Map<?, ?>) out.get("deposit");
        assertThat(dec(dep.get("deducted"))).isEqualByComparingTo("800");
        assertThat(dec(dep.get("refundable"))).isEqualByComparingTo("4200");
        assertThat(deposit(resident, s.hostel())).isEqualByComparingTo("4200");
        assertThat(jdbc.queryForObject("""
                SELECT reason FROM security_deposit_transactions
                WHERE resident_id = ? AND transaction_type = 'DEDUCTION' ORDER BY created_at DESC LIMIT 1
                """, String.class, resident)).isEqualTo("Broken fan");
    }

    @Test
    @DisplayName("a deposit deduction never exceeds what is held")
    void deductionCapped() {
        Setup s = setup("cap", true);
        UUID resident = checkIn(s, "Capped", 9, null);
        post("/api/v1/residents/" + resident + "/deposit-transactions", Map.of("transactionType", "COLLECTION",
                "amount", 1000, "transactionDate", TODAY.minusDays(9).toString()), s.token(), s.hostel());

        Map<String, Object> out = checkout(s, resident, Map.of("checkedOutOn", TODAY.toString(),
                "deductAmount", 5000));
        assertThat(dec(((Map<?, ?>) out.get("deposit")).get("deducted"))).isEqualByComparingTo("1000");
        assertThat(deposit(resident, s.hostel())).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("the checkout date can be earlier, but not in the future or before he joined")
    void checkoutDateRules() {
        Setup s = setup("date", false);
        UUID resident = checkIn(s, "Dated", 20, null);

        assertThat(post("/api/v1/residents/" + resident + "/checkouts",
                Map.of("checkedOutOn", TODAY.plusDays(1).toString()), s.token(), s.hostel()).status).isEqualTo(400);
        assertThat(post("/api/v1/residents/" + resident + "/checkouts",
                Map.of("checkedOutOn", TODAY.minusDays(30).toString()), s.token(), s.hostel()).status).isEqualTo(400);

        // three days ago: 17 days of 6000/30 = 3400
        checkout(s, resident, Map.of("checkedOutOn", TODAY.minusDays(3).toString()));
        assertThat(rent(resident, s.hostel())).isEqualByComparingTo("3400");
    }

    @Test
    @DisplayName("a daily stay split by a rate change settles only the half he is in")
    void dailySplitStay() {
        Setup s = setup("daily", false);
        Map<String, Object> extra = new HashMap<>();
        extra.put("billingMode", "DAILY");
        extra.put("stayDays", 6);
        extra.put("dailyRate", 300);
        UUID resident = checkIn(s, "Daily", 4, extra);

        // rate goes 300 -> 350 today: the stay splits in two
        patch("/api/v1/rooms/" + s.room() + "/rates", Map.of("dailyRate", 350, "applyToResidents", true,
                "rentChange", "SPLIT"), s.token(), s.hostel());

        checkout(s, resident, Map.of("checkedOutOn", TODAY.toString()));
        // 4 days at 300 = 1200; the half from today on is never earned
        assertThat(rent(resident, s.hostel())).isEqualByComparingTo("1200");
    }

    @Test
    @DisplayName("a resident who left owing stays in dues, but not in who pays next")
    void checkedOutStaysInDuesOnly() {
        Setup s = setup("soon", false);
        UUID resident = checkIn(s, "Left Owing", 9, null);
        checkout(s, resident, Map.of("checkedOutOn", TODAY.toString()));

        Map<String, Object> balances = get("/api/v1/rent-balances?filter=due", s.token(), s.hostel()).body;
        assertThat(String.valueOf(balances)).as("he still owes, so he is in the dues list").contains("Left Owing");
        Map<?, ?> counts = (Map<?, ?>) balances.get("counts");
        assertThat(((Number) counts.get("due")).longValue()).isEqualTo(1);
        assertThat(((Number) counts.get("soon")).longValue()).as("nothing left to bill him").isZero();

        // and the money can still be collected
        Res paid = post("/api/v1/payments", Map.of("residentId", resident.toString(), "amount", 1800,
                "paymentDate", TODAY.toString(), "method", "CASH"), s.token(), s.hostel());
        assertThat(paid.status).as("a checked out resident can still clear his dues: %s", paid.body).isEqualTo(201);
        Map<String, Object> after = get("/api/v1/rent-balances?filter=due", s.token(), s.hostel()).body;
        assertThat(((Number) ((Map<?, ?>) after.get("counts")).get("due")).longValue()).isZero();
    }

    @Test
    @DisplayName("the owner can charge what he likes for the stay")
    void chargeOverride() {
        Setup s = setup("charge", false);
        UUID resident = checkIn(s, "Negotiated", 9, null);

        Map<String, Object> preview = get("/api/v1/residents/" + resident + "/checkout-preview?on=" + TODAY
                + "&charge=3000", s.token(), s.hostel()).body;
        assertThat(dec(preview.get("rentBilled"))).as("preview follows the charge").isEqualByComparingTo("3000");
        assertThat(dec(preview.get("amountDue"))).isEqualByComparingTo("3000");

        checkout(s, resident, Map.of("checkedOutOn", TODAY.toString(), "chargeAmount", 3000));
        assertThat(rent(resident, s.hostel())).as("9 days would be 1800 - he charged 3000")
                .isEqualByComparingTo("3000");
    }

    @Test
    @DisplayName("the preview lists the charge being settled even when he has already paid it")
    void previewLines() {
        Setup s = setup("lines", false);
        UUID resident = checkIn(s, "Paid Ahead", 10, null);
        pay(s, resident, 6000);

        Map<String, Object> preview = get("/api/v1/residents/" + resident + "/checkout-preview?on=" + TODAY,
                s.token(), s.hostel()).body;
        List<Map<String, Object>> lines = (List<Map<String, Object>>) preview.get("lines");

        assertThat(lines).as("the charge this checkout cuts, paid or not").hasSize(1);
        assertThat(lines.get(0).get("settled")).isEqualTo(true);
        assertThat(dec(lines.get(0).get("amount"))).as("10 days of 6000/30").isEqualByComparingTo("2000");
        assertThat(dec(preview.get("nowCharged"))).isEqualByComparingTo("2000");
        assertThat(dec(preview.get("unusedRent"))).as("6000 paid, 2000 billed").isEqualByComparingTo("4000");
    }

    @Test
    @DisplayName("older dues are told apart from the bill being settled, and paid old bills are not dues")
    void earlierDues() {
        Setup s = setup("earlier", false);
        Map<String, Object> extra = new HashMap<>();
        extra.put("billingMethod", "FIRST_OF_MONTH");
        extra.put("joinedOn", TODAY.minusDays(40).toString());
        UUID resident = checkIn(s, "Old Dues", 40, extra);

        // the proration before the cycle is an earlier charge, unpaid
        Map<String, Object> before = get("/api/v1/residents/" + resident + "/checkout-preview?on=" + TODAY,
                s.token(), s.hostel()).body;
        List<Map<String, Object>> lines = (List<Map<String, Object>>) before.get("lines");
        BigDecimal lineOwed = lines.stream().map(l -> dec(l.get("outstanding")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal earlier = dec(before.get("amountDue")).subtract(lineOwed);
        assertThat(earlier).as("the earlier charge is what is owed beyond the lines").isGreaterThan(BigDecimal.ZERO);

        // pay exactly the earlier charge: it stops being dues, the lines still are
        pay(s, resident, earlier.doubleValue());
        Map<String, Object> after = get("/api/v1/residents/" + resident + "/checkout-preview?on=" + TODAY,
                s.token(), s.hostel()).body;
        List<Map<String, Object>> linesAfter = (List<Map<String, Object>>) after.get("lines");
        BigDecimal lineOwedAfter = linesAfter.stream().map(l -> dec(l.get("outstanding")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(dec(after.get("amountDue")).subtract(lineOwedAfter))
                .as("nothing older is owed now").isEqualByComparingTo("0");
        assertThat(lineOwedAfter).as("the bill being settled is still owed")
                .isEqualByComparingTo(dec(after.get("nowCharged")));
    }

    @Test
    @DisplayName("a negative charge is refused, and a second checkout says he has already left")
    void reviewFixes() {
        Setup s = setup("review", false);
        UUID resident = checkIn(s, "Reviewed", 9, null);

        Res negative = post("/api/v1/residents/" + resident + "/checkouts",
                Map.of("checkedOutOn", TODAY.toString(), "chargeAmount", -100), s.token(), s.hostel());
        assertThat(negative.status).as("negative charge: %s", negative.body).isEqualTo(400);
        assertThat(String.valueOf(negative.body)).contains("can't be negative");

        Res negativePreview = get("/api/v1/residents/" + resident + "/checkout-preview?on=" + TODAY + "&charge=-100",
                s.token(), s.hostel());
        assertThat(negativePreview.status).isEqualTo(400);

        checkout(s, resident, Map.of("checkedOutOn", TODAY.toString()));

        Res again = post("/api/v1/residents/" + resident + "/checkouts",
                Map.of("checkedOutOn", TODAY.toString()), s.token(), s.hostel());
        assertThat(again.status).as("second checkout").isEqualTo(409);
        assertThat(String.valueOf(again.body)).contains("already checked out");

        Res previewAfter = get("/api/v1/residents/" + resident + "/checkout-preview?on=" + TODAY,
                s.token(), s.hostel());
        assertThat(previewAfter.status).isEqualTo(409);
    }

    @Test
    @DisplayName("the preview lists the earlier bills too, newest first")
    void previewEarlierLines() {
        Setup s = setup("el", false);
        Map<String, Object> extra = new HashMap<>();
        extra.put("billingMethod", "FIRST_OF_MONTH");
        extra.put("joinedOn", TODAY.minusDays(40).toString());
        UUID resident = checkIn(s, "Old Bill", 40, extra);

        Map<String, Object> preview = get("/api/v1/residents/" + resident + "/checkout-preview?on=" + TODAY,
                s.token(), s.hostel()).body;
        List<Map<String, Object>> lines = (List<Map<String, Object>>) preview.get("lines");
        List<Map<String, Object>> earlier = (List<Map<String, Object>>) preview.get("earlierLines");

        assertThat(lines).as("the cycle being settled").hasSize(1);
        assertThat(earlier).as("the proration before it").hasSize(1);
        assertThat(dec(earlier.get(0).get("amount"))).isGreaterThan(BigDecimal.ZERO);
        assertThat(String.valueOf(earlier.get(0).get("to")))
                .as("an earlier bill ends where the settled cycle starts")
                .isEqualTo(String.valueOf(lines.get(0).get("from")));
        assertThat(dec(earlier.get(0).get("outstanding"))).as("it is unpaid").isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("two checkouts arriving together settle once")
    void concurrentCheckout() throws Exception {
        Setup s = setup("race", true);
        UUID resident = checkIn(s, "Racer", 9, null);
        post("/api/v1/residents/" + resident + "/deposit-transactions",
                Map.of("transactionType", "COLLECTION", "amount", 1000, "transactionDate", TODAY.minusDays(9).toString()),
                s.token(), s.hostel());

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Res> checkout = () -> post(
                    "/api/v1/residents/" + resident + "/checkouts",
                    Map.of("checkedOutOn", TODAY.toString(), "deductAmount", 500), s.token(), s.hostel());
            java.util.concurrent.Future<Res> first = pool.submit(checkout);
            java.util.concurrent.Future<Res> second = pool.submit(checkout);
            java.util.List<Integer> statuses = new java.util.ArrayList<>();
            statuses.add(first.get().status);
            statuses.add(second.get().status);
            java.util.Collections.sort(statuses);
            assertThat(statuses).as("one settles, the other is told he has left").containsExactly(200, 409);
        } finally {
            pool.shutdownNow();
        }

        // the deposit was taken once, not twice
        BigDecimal held = jdbc.queryForObject("""
                SELECT COALESCE(sum(CASE transaction_type WHEN 'COLLECTION' THEN amount ELSE -amount END), 0)
                FROM security_deposit_transactions WHERE resident_id = ? AND hostel_id = ?
                """, BigDecimal.class, resident, s.hostel());
        assertThat(held).as("one deduction of 500, not two").isEqualByComparingTo("500");
    }

    @Test
    @DisplayName("the preview shows the settlement and writes nothing")
    void previewWritesNothing() {
        Setup s = setup("prev", true);
        UUID resident = checkIn(s, "Preview", 9, null);
        pay(s, resident, 6000);
        post("/api/v1/residents/" + resident + "/deposit-transactions", Map.of("transactionType", "COLLECTION",
                "amount", 5000, "transactionDate", TODAY.minusDays(9).toString()), s.token(), s.hostel());

        BigDecimal rentBefore = rent(resident, s.hostel());
        BigDecimal paidBefore = paid(resident, s.hostel());

        Map<String, Object> preview = get("/api/v1/residents/" + resident + "/checkout-preview?on=" + TODAY,
                s.token(), s.hostel()).body;

        assertThat(dec(preview.get("nowCharged"))).isEqualByComparingTo("1800");
        assertThat(dec(preview.get("rentBilled"))).as("the rent for the stay, not the retained part")
                .isEqualByComparingTo("1800");
        assertThat(dec(preview.get("totalPaid"))).isEqualByComparingTo("6000");
        assertThat(dec(preview.get("unusedRent"))).isEqualByComparingTo("4200");
        assertThat(dec(preview.get("depositHeld"))).isEqualByComparingTo("5000");

        assertThat(rent(resident, s.hostel())).as("the preview changed nothing").isEqualByComparingTo(rentBefore);
        assertThat(paid(resident, s.hostel())).isEqualByComparingTo(paidBefore);
        assertThat(get("/api/v1/residents/" + resident, s.token(), s.hostel()).body.get("status")).isEqualTo("ACTIVE");
    }
}
