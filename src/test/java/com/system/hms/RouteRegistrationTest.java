package com.system.hms;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the public API surface. Splitting one controller into several must not
 * add, drop or re-path a single endpoint, so this asserts the exact inventory.
 */
class RouteRegistrationTest extends PostgresTestBase {

    @Autowired
    RequestMappingHandlerMapping mappings;

    private Set<String> routes() {
        Set<String> routes = new TreeSet<>();
        for (var entry : mappings.getHandlerMethods().entrySet()) {
            RequestMappingInfo info = entry.getKey();
            Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith("/api/v1")) continue;
                if (methods.isEmpty()) {
                    routes.add("ANY " + pattern);
                } else {
                    methods.forEach(method -> routes.add(method + " " + pattern));
                }
            }
        }
        return routes;
    }

    @Test
    void everyEndpointIsStillRegistered() {
        List<String> expected = List.of(
                "GET /api/v1/auth/me",
                "GET /api/v1/beds",
                "GET /api/v1/dashboard",
                "GET /api/v1/hostels",
                "GET /api/v1/payments",
                "GET /api/v1/rent-balances",
                "GET /api/v1/rent-records",
                "GET /api/v1/residents",
                "GET /api/v1/residents/{residentId}",
                "GET /api/v1/residents/{residentId}/deposit-transactions",
                "GET /api/v1/rooms",
                "GET /api/v1/rooms/{roomId}",
            "GET /api/v1/reports/overview",
            "DELETE /api/v1/residents/{residentId}",
            "PATCH /api/v1/hostels/{hostelId}",
            "PATCH /api/v1/residents/{residentId}",
                "PATCH /api/v1/residents/{residentId}/rent-terms",
                "PATCH /api/v1/rooms/{roomId}/beds",
            "DELETE /api/v1/rooms/{roomId}",
            "PATCH /api/v1/rooms/{roomId}/note",
            "PATCH /api/v1/rooms/{roomId}/restore",
                "PATCH /api/v1/rooms/{roomId}/rates",
                "POST /api/v1/admin/owners",
                "POST /api/v1/auth/login",
                "POST /api/v1/auth/logout",
                "POST /api/v1/auth/refresh",
                "POST /api/v1/hostels",
                "POST /api/v1/payments",
                "POST /api/v1/residents",
                "POST /api/v1/residents/{residentId}/bed-allocations",
                "GET /api/v1/residents/{residentId}/checkout-preview",
                "POST /api/v1/residents/{residentId}/checkouts",
                "POST /api/v1/residents/{residentId}/deposit-transactions",
                "POST /api/v1/residents/{residentId}/rent-terms/preview",
                "POST /api/v1/residents/{residentId}/room-changes",
                "POST /api/v1/rooms");

        Set<String> registered = routes();
        assertThat(registered)
                .as("registered API routes: %s", registered)
                .containsExactlyInAnyOrderElementsOf(expected);
    }
}
