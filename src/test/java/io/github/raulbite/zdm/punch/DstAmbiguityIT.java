package io.github.raulbite.zdm.punch;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raulbite.zdm.batch.AmbiguousTimeReport;
import io.github.raulbite.zdm.batch.MigrationJobs;
import io.github.raulbite.zdm.batch.ReconciliationRepository;
import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.phase.PhaseService;
import io.github.raulbite.zdm.support.Jobs;
import io.github.raulbite.zdm.support.PostgresIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 2026-11-01 01:30 happens twice in New York: 05:30Z (EDT) and 06:30Z (EST).
 * punch_legacy stores only "01:30 America/New_York", so it cannot tell them apart.
 */
class DstAmbiguityIT extends PostgresIntegrationTest {

    static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    static final Instant FIRST_0130 = Instant.parse("2026-11-01T05:30:00Z");
    static final Instant SECOND_0130 = Instant.parse("2026-11-01T06:30:00Z");

    @Autowired PunchService punches;
    @Autowired PhaseService phases;
    @Autowired MigrationJobs jobs;
    @Autowired ReconciliationRepository reconciliation;
    @Autowired AmbiguousTimeReport ambiguousTimes;

    @Test
    void reportsLegacyPunchesInTheRepeatedHourOnly() {
        jdbc.update("""
                INSERT INTO punch_legacy (id, employee_code, punch_time, site_tz, punch_type) VALUES
                  (1, 'E1', '2026-11-01 01:30', 'America/New_York', 'I'),
                  (2, 'E1', '2026-11-01 01:00', 'America/Chicago', 'O'),
                  (3, 'E1', '2026-11-01 00:59', 'America/New_York', 'I'),
                  (4, 'E1', '2026-11-01 02:00', 'America/New_York', 'O'),
                  (5, 'E1', '2026-03-08 02:30', 'America/New_York', 'I'),
                  (6, 'E1', '2026-11-01 01:30', 'UTC', 'I')
                """);

        assertThat(ambiguousTimes.run()).isEqualTo(new AmbiguousTimeReport.Report(2, java.util.List.of(1L, 2L)));
    }

    @Test
    void anAmbiguousLegacyPunchReadsTheSameBeforeAndAfterCutover() throws Exception {
        jdbc.update("INSERT INTO punch_legacy (employee_code, punch_time, site_tz, punch_type) "
                + "VALUES ('E1', '2026-11-01 01:30', 'America/New_York', 'I')");
        long id = jdbc.queryForObject("SELECT max(id) FROM punch_legacy", Long.class);
        Instant beforeMigration = punches.find(id).orElseThrow().punchedAt();

        migrateToReadNew();

        assertThat(punches.find(id).orElseThrow().punchedAt()).isEqualTo(beforeMigration).isEqualTo(SECOND_0130);
    }

    @Test
    void dualWrittenPunchesInTheRepeatedHourReconcileClean() throws Exception {
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        Punch first = punches.create(new PunchRequest("E1", FIRST_0130, NEW_YORK, PunchType.IN));
        Punch second = punches.create(new PunchRequest("E1", SECOND_0130, NEW_YORK, PunchType.OUT));

        migrateToReadNew();

        // The new table keeps the exact instant that legacy could not hold.
        assertThat(punches.find(first.id()).orElseThrow().punchedAt()).isEqualTo(FIRST_0130);
        assertThat(punches.find(second.id()).orElseThrow().punchedAt()).isEqualTo(SECOND_0130);
    }

    private void migrateToReadNew() throws Exception {
        if (phases.current() == MigrationPhase.LEGACY_ONLY) {
            phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        }
        Jobs.await(jobs, jobs.startBackfill(), Duration.ofMinutes(1));
        Jobs.await(jobs, jobs.startReconciliation(), Duration.ofMinutes(1));
        assertThat(reconciliation.latestRunIsClean()).as("reconciliation is clean").isTrue();
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_NEW);
    }
}
