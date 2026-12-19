package com.system.hms;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaSmokeTest extends PostgresTestBase {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void flywayCreatesTheSchema() {
        Integer tables = jdbc.queryForObject(
                "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'", Integer.class);
        assertThat(tables).isGreaterThanOrEqualTo(12);

        Integer migrations = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE success", Integer.class);
        assertThat(migrations).as("applied migrations").isGreaterThanOrEqualTo(2);

        // the tables the money logic depends on must exist
        for (String table : new String[]{"owners", "hostels", "rooms", "beds", "residents",
                "rent_records", "rent_payments", "rent_payment_allocations",
                "resident_rent_terms", "security_deposit_transactions"}) {
            assertThat(jdbc.queryForObject(
                    "SELECT to_regclass(?) IS NOT NULL", Boolean.class, "public." + table))
                    .as("table %s", table).isTrue();
        }
    }
}
