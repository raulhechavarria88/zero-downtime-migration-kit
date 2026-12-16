package io.github.raulbite.zdm.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Runs the real migration scripts, including the contract step, against a database of its own. */
@Testcontainers
class ContractMigrationIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @Test
    void dropsLegacyOnlyOnceThePhaseIsNewOnly() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        Flyway expandOnly = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load();
        Flyway withContract = Flyway.configure().dataSource(dataSource)
                .locations("classpath:db/migration", "classpath:db/contract").load();

        expandOnly.migrate();
        jdbc.update("UPDATE migration_state SET phase = 'DUAL_WRITE_READ_NEW'");

        assertThatThrownBy(withContract::migrate)
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("phase must be NEW_ONLY");
        assertThat(tableExists(jdbc, "punch_legacy")).isTrue();

        // The failed attempt is recorded; Flyway needs it repaired before trying again.
        withContract.repair();
        jdbc.update("UPDATE migration_state SET phase = 'NEW_ONLY'");
        withContract.migrate();

        assertThat(tableExists(jdbc, "punch_legacy")).isFalse();
        assertThat(tableExists(jdbc, "punch")).isTrue();
        // The shared id sequence survives, because V2 detached it from the legacy table.
        assertThat(jdbc.queryForObject("SELECT nextval('punch_id_seq')", Long.class)).isPositive();
    }

    private static boolean tableExists(JdbcTemplate jdbc, String table) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, table));
    }
}
