package com.system.hms;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reports which /residents routes Spring actually registered. If a route is
 * missing here it is a compilation/annotation problem; if it is present but the
 * HTTP call still 404s, it is a request-matching problem.
 */
class RouteRegistrationTest extends PostgresTestBase {

    @Autowired
    RequestMappingHandlerMapping mappings;

    @Test
    void residentDetailRoutesAreRegistered() {
        List<String> patterns = mappings.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getPatternValues().stream())
                .filter(pattern -> pattern.contains("/residents"))
                .sorted()
                .toList();

        assertThat(patterns)
                .as("registered /residents routes: %s", patterns)
                .contains("/api/v1/residents/{residentId}");
    }
}
