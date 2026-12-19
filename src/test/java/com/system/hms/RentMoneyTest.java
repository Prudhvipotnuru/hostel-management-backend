package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The money rules the whole product rests on: what a resident owes, what they
 * have paid, and when an overpayment becomes credit.
 */
class RentMoneyTest extends ApiTestSupport {

    private static BigDecimal amount(Map<String, Object> row, String key) {
        return new BigDecimal(String.valueOf(row.get(key)));
    }

    @Test
    @DisplayName("check-in bills one month, payments reduce the balance, overpayment becomes credit")
    void rentBalanceFollowsPayments() {
        String token = provisionOwner("money-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5000);
        createRoom(token, hostel, "101", 2);
        Object bedId = beds(token, hostel).get(0).get("id");
        UUID resident = checkIn(token, hostel, "Ravi Kumar", "9" + System.nanoTime() % 1000000000L, bedId, 5000);

        assertThat(resident).as("resident should be created").isNotNull();

        Map<String, Object> fresh = balanceOf(token, hostel, resident);
        assertThat(amount(fresh, "totalRent")).isEqualByComparingTo("5000");
        assertThat(amount(fresh, "amountDue")).isEqualByComparingTo("5000");
        assertThat(amount(fresh, "rentCredit")).isEqualByComparingTo("0");

        assertThat(recordPayment(token, hostel, resident, 2000).is2xx()).isTrue();
        Map<String, Object> partial = balanceOf(token, hostel, resident);
        assertThat(amount(partial, "amountDue")).isEqualByComparingTo("3000");
        assertThat(amount(partial, "rentCredit")).isEqualByComparingTo("0");

        assertThat(recordPayment(token, hostel, resident, 3000).is2xx()).isTrue();
        Map<String, Object> settled = balanceOf(token, hostel, resident);
        assertThat(amount(settled, "amountDue")).isEqualByComparingTo("0");
        assertThat(amount(settled, "rentCredit")).isEqualByComparingTo("0");

        assertThat(recordPayment(token, hostel, resident, 1000).is2xx()).isTrue();
        Map<String, Object> overpaid = balanceOf(token, hostel, resident);
        assertThat(amount(overpaid, "amountDue")).isEqualByComparingTo("0");
        assertThat(amount(overpaid, "rentCredit")).isEqualByComparingTo("1000");
    }

    @Test
    @DisplayName("dashboard dues equal the sum of resident balances")
    void dashboardDuesMatchBalances() {
        String token = provisionOwner("dues-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 4000);
        createRoom(token, hostel, "201", 3);
        var bedRows = beds(token, hostel);
        checkIn(token, hostel, "A Person", "91" + System.nanoTime() % 1000000000L, bedRows.get(0).get("id"), 4000);
        checkIn(token, hostel, "B Person", "92" + System.nanoTime() % 1000000000L, bedRows.get(1).get("id"), 4000);

        Map<String, Object> dashboard = get("/api/v1/dashboard", token, hostel).body;
        assertThat(amount(dashboard, "rentDues")).isEqualByComparingTo("8000");
    }
}
