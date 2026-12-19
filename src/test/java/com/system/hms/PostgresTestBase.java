package com.system.hms;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;

/**
 * Boots a real PostgreSQL instance (no Docker needed) and lets Flyway build the
 * schema from the production migrations, so tests exercise the same DDL and
 * constraints the app runs against.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class PostgresTestBase {

    static final EmbeddedPostgres POSTGRES;

    static {
        try {
            POSTGRES = EmbeddedPostgres.builder().start();
        } catch (IOException failure) {
            throw new IllegalStateException("Could not start embedded PostgreSQL", failure);
        }
    }

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "postgres");
        registry.add("hms.jwt.secret", () -> "test-only-jwt-secret-key-for-the-suite-32-bytes");
        registry.add("hms.provisioning-key", () -> "test-only-provisioning-key-for-the-suite-32by");
        registry.add("hms.allow-lan-origins", () -> "false");
    }
}
