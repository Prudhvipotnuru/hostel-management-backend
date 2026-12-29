package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** A password can be guessed ten times; the eleventh is told to wait. */
class LoginThrottleTest extends ApiTestSupport {

    @Test
    @DisplayName("after ten wrong passwords the identifier waits, and a good password waits too")
    void throttle() {
        String email = "throttle-" + UUID.randomUUID() + "@test.local";
        provisionOwner(email);
        Map<String, Object> wrong = Map.of("identifier", email, "password", "not-the-password");
        Map<String, Object> right = Map.of("identifier", email, "password", "TestPassword123!");

        for (int i = 0; i < 10; i++) {
            Res attempt = send("POST", "/api/v1/auth/login", wrong, null, null, null, null);
            assertThat(attempt.status).as("attempt %d", i + 1).isEqualTo(401);
        }

        Res blocked = send("POST", "/api/v1/auth/login", right, null, null, null, null);
        assertThat(blocked.status).as("blocked: %s", blocked.body).isEqualTo(429);
        assertThat(String.valueOf(blocked.body)).contains("Too many attempts");

        // the brake is per identifier: someone else's login is untouched
        String other = "throttle-other-" + UUID.randomUUID() + "@test.local";
        provisionOwner(other);
        Res otherLogin = send("POST", "/api/v1/auth/login",
                Map.of("identifier", other, "password", "TestPassword123!"), null, null, null, null);
        assertThat(otherLogin.status).as("another owner: %s", otherLogin.body).isEqualTo(200);
    }

    @Test
    @DisplayName("an attacker guessing from his own address cannot lock the owner out")
    void otherAddressIsNotLockedOut() {
        String email = "lockout-" + UUID.randomUUID() + "@test.local";
        provisionOwner(email);
        Map<String, Object> wrong = Map.of("identifier", email, "password", "not-the-password");
        Map<String, Object> right = Map.of("identifier", email, "password", "TestPassword123!");

        for (int i = 0; i < 10; i++) {
            send("POST", "/api/v1/auth/login", wrong, null, null, "X-Forwarded-For", "9.9.9.9");
        }
        Res attacker = send("POST", "/api/v1/auth/login", right, null, null, "X-Forwarded-For", "9.9.9.9");
        assertThat(attacker.status).as("the attacker is blocked: %s", attacker.body).isEqualTo(429);

        Res owner = send("POST", "/api/v1/auth/login", right, null, null, "X-Forwarded-For", "8.8.8.8");
        assertThat(owner.status).as("the owner, from his own address, still gets in: %s", owner.body).isEqualTo(200);
    }

    @Test
    @DisplayName("writing a phone number differently does not buy more guesses")
    void phoneFormattingSharesTheBrake() {
        String phone = "9" + String.format("%09d", Math.abs(UUID.randomUUID().getMostSignificantBits() % 1_000_000_000L));
        send("POST", "/api/v1/admin/owners", Map.of("fullName", "Phone Owner", "phoneNumber", phone,
                "password", "TestPassword123!"), null, null, "X-Provisioning-Key", PROVISIONING_KEY);

        String spaced = phone.substring(0, 5) + " " + phone.substring(5);
        String dashed = phone.substring(0, 5) + "-" + phone.substring(5);
        String bracketed = "(" + phone.substring(0, 5) + ") " + phone.substring(5);
        List<String> writings = List.of(phone, spaced, dashed, bracketed);

        for (int i = 0; i < 10; i++) {
            Res attempt = send("POST", "/api/v1/auth/login",
                    Map.of("identifier", writings.get(i % writings.size()), "password", "wrong"), null, null, null, null);
            assertThat(attempt.status).as("attempt %d", i + 1).isEqualTo(401);
        }
        Res blocked = send("POST", "/api/v1/auth/login", Map.of("identifier", spaced, "password", "TestPassword123!"),
                null, null, null, null);
        assertThat(blocked.status).as("one account, one brake: %s", blocked.body).isEqualTo(429);
    }

    @Test
    @DisplayName("a good password before the limit clears the count")
    void successClears() {
        String email = "clears-" + UUID.randomUUID() + "@test.local";
        provisionOwner(email);
        for (int i = 0; i < 9; i++) {
            send("POST", "/api/v1/auth/login", Map.of("identifier", email, "password", "wrong"), null, null, null, null);
        }
        assertThat(send("POST", "/api/v1/auth/login", Map.of("identifier", email, "password", "TestPassword123!"),
                null, null, null, null).status).isEqualTo(200);

        for (int i = 0; i < 9; i++) {
            Res attempt = send("POST", "/api/v1/auth/login", Map.of("identifier", email, "password", "wrong"), null, null, null, null);
            assertThat(attempt.status).as("after a good login the count started over (%d)", i + 1).isEqualTo(401);
        }
    }
}
