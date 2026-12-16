package io.github.raulbite.zdm.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One PostgreSQL container for every integration test class, started once per JVM.
 * Each test starts from an empty database in LEGACY_ONLY.
 */
@SpringBootTest
@TestPropertySource(properties = {
        "zdm.phase-cache-ttl=0s",
        "zdm.backfill.chunk-size=200",
        "zdm.reconcile.bucket-size=1000"})
public abstract class PostgresIntegrationTest {

    @ServiceConnection
    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    static {
        POSTGRES.start();
    }

    @Autowired
    protected JdbcTemplate jdbc;

    @BeforeEach
    void resetDatabase() {
        jdbc.execute("TRUNCATE punch_legacy, punch, reconciliation_result, reconciliation_run");
        jdbc.execute("ALTER SEQUENCE punch_id_seq RESTART");
        jdbc.update("UPDATE migration_state SET phase = 'LEGACY_ONLY'");
    }

    /** Inserts legacy rows at daytime hours in three zones, ids 1..rows when the table is fresh. */
    protected void seedLegacy(int rows) {
        jdbc.update("""
                INSERT INTO punch_legacy (employee_code, punch_time, site_tz, punch_type)
                SELECT 'E' || (g % 500),
                       timestamp '2026-01-05 06:00' + (g % 90) * interval '1 day' + (g % 600) * interval '1 minute',
                       (ARRAY['America/New_York','America/Chicago','UTC'])[1 + g % 3],
                       CASE WHEN g % 2 = 0 THEN 'I' ELSE 'O' END
                FROM generate_series(1, ?) g
                """, rows);
    }
}
