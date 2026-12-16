package io.github.raulbite.zdm.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.raulbite.zdm.phase.IllegalPhaseChangeException;
import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.phase.PhaseService;
import io.github.raulbite.zdm.punch.PunchRequest;
import io.github.raulbite.zdm.punch.PunchService;
import io.github.raulbite.zdm.punch.PunchType;
import io.github.raulbite.zdm.support.Jobs;
import io.github.raulbite.zdm.support.PostgresIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class RepairJobIT extends PostgresIntegrationTest {

    @Autowired MigrationJobs jobs;
    @Autowired PhaseService phases;
    @Autowired PunchService punches;
    @Autowired ReconciliationRepository reconciliation;

    @Test
    void fixesMissingChangedAndOrphanRowsAndLeavesTheRestAlone() throws Exception {
        seedLegacy(3_000);
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        // A dual-written punch in the repeated autumn hour: the target holds an instant legacy cannot.
        long exact = punches.create(new PunchRequest("E1", Instant.parse("2026-11-01T05:30:00Z"),
                ZoneId.of("America/New_York"), PunchType.IN)).id();
        Jobs.await(jobs, jobs.startBackfill(), Duration.ofMinutes(1));

        // Damage the copy in the three ways a broken migration can.
        jdbc.update("DELETE FROM punch WHERE id BETWEEN 10 AND 19");
        jdbc.update("UPDATE punch SET punch_type = 'OUT' WHERE id = 1500 AND punch_type = 'IN'");
        jdbc.update("UPDATE punch SET employee_code = 'WRONG' WHERE id = 2500");
        jdbc.update("INSERT INTO punch (id, employee_code, punched_at, site_zone, punch_type) "
                + "VALUES (900000, 'GHOST', now(), 'UTC', 'IN')");

        ReconciliationRepository.RunSummary dirty = reconcile();
        assertThat(dirty.mismatchedBuckets()).isPositive();

        JobView repair = Jobs.await(jobs, jobs.startRepair(dirty.runId()), Duration.ofMinutes(1));
        assertThat(repair.status()).isEqualTo("COMPLETED");

        assertThat(reconcile().clean()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM punch WHERE id = 900000", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT punched_at = timestamptz '2026-11-01T05:30:00Z' FROM punch WHERE id = ?",
                Boolean.class, exact)).as("exact instant kept").isTrue();
    }

    @Test
    void refusesToRepairOutsideDualWriteReadLegacy() {
        assertThatThrownBy(() -> jobs.startRepair(1))
                .isInstanceOf(IllegalPhaseChangeException.class);
    }

    @Test
    void refusesToRepairAnUnknownRun() {
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);

        assertThatThrownBy(() -> jobs.startRepair(42)).isInstanceOf(JobConflictException.class);
    }

    private ReconciliationRepository.RunSummary reconcile() throws Exception {
        Jobs.await(jobs, jobs.startReconciliation(), Duration.ofMinutes(1));
        long runId = jdbc.queryForObject("SELECT max(run_id) FROM reconciliation_run", Long.class);
        return reconciliation.summary(runId).orElseThrow();
    }
}
