package io.github.raulbite.zdm.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raulbite.zdm.batch.MigrationJobs;
import io.github.raulbite.zdm.batch.ReconciliationRepository;
import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.phase.PhaseService;
import io.github.raulbite.zdm.punch.PunchRequest;
import io.github.raulbite.zdm.punch.PunchService;
import io.github.raulbite.zdm.punch.PunchType;
import io.github.raulbite.zdm.support.Jobs;
import io.github.raulbite.zdm.support.OutboxIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class OutboxRepairIT extends OutboxIntegrationTest {

    @Autowired MigrationJobs jobs;
    @Autowired PhaseService phases;
    @Autowired PunchService punches;
    @Autowired ReconciliationRepository reconciliation;

    @Test
    void repairsTheTargetDatabaseThroughTheOutbox() throws Exception {
        seedLegacy(3_000);
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        // Dual-written before the backfill, with an instant legacy cannot hold: must survive both.
        long exact = punches.create(new PunchRequest("E1", Instant.parse("2026-11-01T05:30:00Z"),
                ZoneId.of("America/New_York"), PunchType.IN)).id();
        Jobs.await(jobs, jobs.startBackfill(), Duration.ofMinutes(1));
        awaitOutboxDrained(Duration.ofSeconds(30));
        assertThat(targetCount()).isEqualTo(3_001);

        target.jdbc().update("DELETE FROM punch WHERE id BETWEEN 10 AND 19");
        target.jdbc().update("UPDATE punch SET employee_code = 'WRONG' WHERE id = 2500");
        target.jdbc().update("INSERT INTO punch (id, employee_code, punched_at, site_zone, punch_type) "
                + "VALUES (900000, 'GHOST', now(), 'UTC', 'IN')");
        ReconciliationRepository.RunSummary dirty = reconcile();
        assertThat(dirty.mismatchedBuckets()).isPositive();

        Jobs.await(jobs, jobs.startRepair(dirty.runId()), Duration.ofMinutes(1));
        awaitOutboxDrained(Duration.ofSeconds(30));

        assertThat(reconcile().clean()).isTrue();
        assertThat(targetCount()).isEqualTo(3_001);
        assertThat(target.jdbc().queryForObject(
                "SELECT punched_at = timestamptz '2026-11-01T05:30:00Z' FROM punch WHERE id = ?", Boolean.class, exact))
                .as("exact instant kept").isTrue();
    }

    private ReconciliationRepository.RunSummary reconcile() throws Exception {
        Jobs.await(jobs, jobs.startReconciliation(), Duration.ofMinutes(1));
        long runId = jdbc.queryForObject("SELECT max(run_id) FROM reconciliation_run", Long.class);
        return reconciliation.summary(runId).orElseThrow();
    }
}
