package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The dues screen needs a date, not just an amount. */
class BalanceDueDateTest extends ApiTestSupport {

    @Test
    @DisplayName("a resident with dues carries the earliest unpaid due date")
    void nextDueDateIsTheEarliestUnpaid() {
        String token = provisionOwner("duedate-" + UUID.randomUUID() + "@test.local");
        UUID hostel = createHostel(token, 5000);
        createRoom(token, hostel, "D-1", 1);
        Object bed = beds(token, hostel).get(0).get("id");

        var body = new java.util.HashMap<String, Object>();
        body.put("fullName", "Due Date Case");
        body.put("phoneNumber", uniquePhone("94"));
        body.put("joinedOn", "2026-03-10");
        body.put("billingMethod", "FIRST_OF_MONTH");
        body.put("monthlyRent", 5000);
        body.put("dailyRate", 300);
        body.put("bedId", bed);
        Res created = post("/api/v1/residents", body, token, hostel);
        assertThat(created.status).isEqualTo(201);
        UUID residentId = UUID.fromString((String) created.body.get("id"));

        Map<String, Object> balance = balanceRowOf(token, hostel, residentId);
        assertThat(balance.get("nextDueDate"))
                .as("a resident who owes money must show when it was due").isNotNull();
        assertThat(new BigDecimal(balance.get("amountDue").toString())).isGreaterThan(BigDecimal.ZERO);

        // settle everything: nothing is due, so there is no next date
        BigDecimal due = new BigDecimal(balance.get("amountDue").toString());
        assertThat(recordPayment(token, hostel, residentId, due.doubleValue()).is2xx()).isTrue();

        Map<String, Object> settled = balanceRowOf(token, hostel, residentId);
        assertThat(new BigDecimal(settled.get("amountDue").toString())).isEqualByComparingTo("0");
        assertThat(settled.get("nextDueDate")).as("nothing outstanding means no due date").isNull();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> balanceRowOf(String token, UUID hostel, UUID residentId) {
        Map<String, Object> page = get("/api/v1/rent-balances?size=100", token, hostel).body;
        List<Map<String, Object>> content = (List<Map<String, Object>>) page.get("content");
        return content.stream()
                .filter(row -> residentId.toString().equals(String.valueOf(row.get("residentId"))))
                .findFirst().orElseThrow();
    }
}
