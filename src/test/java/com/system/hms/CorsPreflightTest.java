package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The browser asks before it sends a PATCH or a DELETE. If the preflight does
 * not answer with the method in Access-Control-Allow-Methods, the request never
 * leaves the browser and the screen just says "nothing happened" - which is how
 * the settings save and the room bed count both failed once.
 */
class CorsPreflightTest extends ApiTestSupport {

    private HttpResponse<String> preflight(String path, String method, String headers) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "http://localhost:5173")
                .header("Access-Control-Request-Method", method)
                .header("Access-Control-Request-Headers", headers)
                .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void assertAllows(String path, String method, String headers) throws Exception {
        HttpResponse<String> response = preflight(path, method, headers);
        assertThat(response.statusCode()).as("preflight status").isEqualTo(200);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin"))
                .as("origin echoed back").isPresent();
        assertThat(response.headers().firstValue("Access-Control-Allow-Methods").orElse(""))
                .as("the method must be listed for " + method + " " + path)
                .contains(method);
    }

    @Test
    @DisplayName("PATCH on a room's beds is allowed through the preflight")
    void patchRoomBeds() throws Exception {
        assertAllows("/api/v1/rooms/00000000-0000-0000-0000-000000000000/beds", "PATCH",
                "authorization,content-type,x-hostel-id");
    }

    @Test
    @DisplayName("every method the app uses is allowed")
    void allMethods() throws Exception {
        assertAllows("/api/v1/hostels/00000000-0000-0000-0000-000000000000", "PATCH", "authorization,content-type");
        assertAllows("/api/v1/rooms/00000000-0000-0000-0000-000000000000", "DELETE", "authorization,content-type,x-hostel-id");
        assertAllows("/api/v1/payments", "POST", "authorization,content-type,idempotency-key");
        assertAllows("/api/v1/rent-balances", "GET", "authorization,x-hostel-id");
    }
}
