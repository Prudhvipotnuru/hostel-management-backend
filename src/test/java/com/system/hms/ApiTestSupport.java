package com.system.hms;

import tools.jackson.databind.ObjectMapper;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Drives the real HTTP API over a random port using the JDK HTTP client, so the
 * tests exercise the security filters, JSON binding and validation exactly as a
 * browser would, without pulling in extra client libraries.
 */
public abstract class ApiTestSupport extends PostgresTestBase {

    protected static final String PROVISIONING_KEY = "test-only-provisioning-key-for-the-suite-32by";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @LocalServerPort
    protected int port;

    /** A response with the bits the tests actually assert on. */
    protected static final class Res {
        final int status;
        final Map<String, Object> body;

        Res(int status, Map<String, Object> body) {
            this.status = status;
            this.body = body;
        }

        boolean is2xx() { return status >= 200 && status < 300; }
        boolean is4xx() { return status >= 400 && status < 500; }

        /** Makes a failed assertion say what the server actually sent back. */
        @Override
        public String toString() {
            return "HTTP " + status + " body=" + body;
        }
    }

    @SuppressWarnings("unchecked")
    protected Res send(String method, String path, Object body, String token, UUID hostelId, String extraHeader, String extraValue) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("Content-Type", "application/json");
            if (token != null) builder.header("Authorization", "Bearer " + token);
            if (hostelId != null) builder.header("X-Hostel-Id", hostelId.toString());
            if (extraHeader != null) builder.header(extraHeader, extraValue);

            String payload = body == null ? "" : JSON.writeValueAsString(body);
            builder.method(method, payload.isEmpty()
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(payload));

            HttpResponse<String> response = CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            Map<String, Object> parsed = Map.of();
            if (response.body() != null && !response.body().isBlank()) {
                try {
                    parsed = JSON.readValue(response.body(), Map.class);
                } catch (Exception ignored) {
                    parsed = Map.of("raw", response.body());
                }
            }
            return new Res(response.statusCode(), parsed);
        } catch (Exception failure) {
            throw new IllegalStateException(method + " " + path + " failed", failure);
        }
    }

    protected Res get(String path, String token, UUID hostelId) {
        return send("GET", path, null, token, hostelId, null, null);
    }

    protected Res post(String path, Object body, String token, UUID hostelId) {
        return send("POST", path, body, token, hostelId, null, null);
    }

    protected Res patch(String path, Object body, String token, UUID hostelId) {
        return send("PATCH", path, body, token, hostelId, null, null);
    }

    /** Creates an owner through the provisioning endpoint and returns their access token. */
    @SuppressWarnings("unchecked")
    protected String provisionOwner(String email) {
        send("POST", "/api/v1/admin/owners", Map.of(
                "fullName", "Owner " + email,
                "email", email,
                "phoneNumber", "9" + Math.abs(email.hashCode() % 1000000000),
                "password", "TestPassword123!"), null, null, "X-Provisioning-Key", PROVISIONING_KEY);

        Res login = send("POST", "/api/v1/auth/login",
                Map.of("identifier", email, "password", "TestPassword123!"), null, null, null, null);
        return (String) login.body.get("accessToken");
    }

    protected UUID createHostel(String token, double monthlyRent) {
        Res hostel = post("/api/v1/hostels", Map.of(
                "name", "Test Hostel", "address", "Test",
                "defaultMonthlyRent", monthlyRent, "defaultDailyRate", 300), token, null);
        return UUID.fromString((String) hostel.body.get("id"));
    }

    protected UUID createRoom(String token, UUID hostelId, String number, int bedCount) {
        Res room = post("/api/v1/rooms",
                Map.of("roomNumber", number, "floorLabel", "1", "bedCount", bedCount), token, hostelId);
        return UUID.fromString((String) room.body.get("id"));
    }

    @SuppressWarnings("unchecked")
    protected List<Map<String, Object>> beds(String token, UUID hostelId) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/beds"))
                    .header("Authorization", "Bearer " + token)
                    .header("X-Hostel-Id", hostelId.toString())
                    .GET().build();
            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            return JSON.readValue(response.body(), List.class);
        } catch (Exception failure) {
            throw new IllegalStateException("could not list beds", failure);
        }
    }

    protected UUID checkIn(String token, UUID hostelId, String name, String phone, Object bedId, double monthlyRent) {
        Map<String, Object> body = new HashMap<>();
        body.put("fullName", name);
        body.put("phoneNumber", phone);
        body.put("joinedOn", LocalDate.now().minusDays(30).toString());
        body.put("billingMethod", "JOINING_DATE");
        body.put("monthlyRent", monthlyRent);
        body.put("dailyRate", 300);
        if (bedId != null) body.put("bedId", bedId);
        Res response = post("/api/v1/residents", body, token, hostelId);
        return response.is2xx() ? UUID.fromString((String) response.body.get("id")) : null;
    }

    protected Res recordPayment(String token, UUID hostelId, UUID residentId, double amount) {
        return post("/api/v1/payments", Map.of(
                "residentId", residentId.toString(),
                "amount", amount,
                "paymentDate", LocalDate.now().toString(),
                "method", "UPI"), token, hostelId);
    }

    @SuppressWarnings("unchecked")
    protected Map<String, Object> balanceOf(String token, UUID hostelId, UUID residentId) {
        List<Map<String, Object>> rows =
                (List<Map<String, Object>>) get("/api/v1/rent-balances?size=200", token, hostelId).body.get("content");
        return rows.stream()
                .filter(row -> residentId.toString().equals(String.valueOf(row.get("residentId"))))
                .findFirst().orElseThrow();
    }


    /** Fetches an endpoint that returns a JSON array rather than an object. */
    @SuppressWarnings("unchecked")
    protected List<Map<String, Object>> getList(String path, String token, UUID hostelId) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("Authorization", "Bearer " + token);
            if (hostelId != null) builder.header("X-Hostel-Id", hostelId.toString());
            HttpResponse<String> response = CLIENT.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("GET " + path + " -> " + response.statusCode() + " " + response.body());
            }
            return JSON.readValue(response.body(), List.class);
        } catch (Exception failure) {
            throw new IllegalStateException("GET " + path + " failed", failure);
        }
    }


    /** The response body exactly as sent, for asserting wire format. */
    protected String getRawBody(String path, String token, UUID hostelId) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("Authorization", "Bearer " + token);
            if (hostelId != null) builder.header("X-Hostel-Id", hostelId.toString());
            return CLIENT.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString()).body();
        } catch (Exception failure) {
            throw new IllegalStateException("GET " + path + " failed", failure);
        }
    }

    protected static String uniquePhone(String prefix) {
        return prefix + String.format("%09d", Math.abs(System.nanoTime() % 1000000000L));
    }
}
