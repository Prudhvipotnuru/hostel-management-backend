package com.system.hms;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

import static org.assertj.core.api.Assertions.assertThat;

/** A public deployment must not accept private-network origins by default. */
class CorsDefaultsTest extends PostgresTestBase {

    @Autowired
    CorsConfigurationSource corsSource;

    private CorsConfiguration configuration() {
        return corsSource.getCorsConfiguration(new MockHttpServletRequest("GET", "/api/v1/hostels"));
    }

    @Test
    @DisplayName("private-network origins are refused when the flag is off")
    void lanOriginsRefusedByDefault() {
        CorsConfiguration configuration = configuration();
        assertThat(configuration).isNotNull();

        assertThat(configuration.checkOrigin("http://192.168.1.5:5173"))
                .as("LAN address must not be accepted by default").isNull();
        assertThat(configuration.checkOrigin("http://10.0.0.7:5173"))
                .as("private 10.x address must not be accepted by default").isNull();
        assertThat(configuration.checkOrigin("http://172.20.1.1:5173"))
                .as("private 172.x address must not be accepted by default").isNull();
    }

    @Test
    @DisplayName("the configured frontend origin is still allowed")
    void configuredOriginAllowed() {
        assertThat(configuration().checkOrigin("http://localhost:5173"))
                .as("hms.frontend-origin must keep working").isNotNull();
    }

    @Test
    @DisplayName("an unrelated public origin is refused")
    void unrelatedOriginRefused() {
        assertThat(configuration().checkOrigin("https://evil.example.com")).isNull();
    }
}
