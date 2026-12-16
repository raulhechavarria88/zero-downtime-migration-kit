package io.github.raulbite.zdm.phase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.raulbite.zdm.batch.MigrationJobs;
import io.github.raulbite.zdm.support.Jobs;
import io.github.raulbite.zdm.support.PostgresIntegrationTest;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class CutoverGateIT extends PostgresIntegrationTest {

    @Autowired PhaseService phases;
    @Autowired MigrationJobs jobs;

    @Test
    void blocksCutoverWithoutAnyReconciliation() {
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);

        assertThatThrownBy(() -> phases.moveTo(MigrationPhase.DUAL_WRITE_READ_NEW))
                .isInstanceOf(IllegalPhaseChangeException.class)
                .hasMessageContaining("cutover blocked");
    }

    @Test
    void blocksCutoverWhenTheLatestRunFoundMismatches() throws Exception {
        seedLegacy(100);
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        // No backfill: every legacy row is missing from the target.
        Jobs.await(jobs, jobs.startReconciliation(), Duration.ofMinutes(1));

        assertThatThrownBy(() -> phases.moveTo(MigrationPhase.DUAL_WRITE_READ_NEW))
                .isInstanceOf(IllegalPhaseChangeException.class);
    }

    @Test
    void blocksCutoverWhenANewerRunHasNotFinished() throws Exception {
        seedLegacy(100);
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        Jobs.await(jobs, jobs.startBackfill(), Duration.ofMinutes(1));
        Jobs.await(jobs, jobs.startReconciliation(), Duration.ofMinutes(1));
        // A later run that is still in progress (or died) has checked only part of the data.
        jdbc.update("INSERT INTO reconciliation_run (run_id, started_at) VALUES (?, now() + interval '1 second')",
                Long.MAX_VALUE);

        assertThatThrownBy(() -> phases.moveTo(MigrationPhase.DUAL_WRITE_READ_NEW))
                .isInstanceOf(IllegalPhaseChangeException.class);
    }

    @Test
    void allowsCutoverAfterACleanCompletedRunAndRollsBack() throws Exception {
        seedLegacy(2_500);
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        Jobs.await(jobs, jobs.startBackfill(), Duration.ofMinutes(1));
        Jobs.await(jobs, jobs.startReconciliation(), Duration.ofMinutes(1));

        assertThat(phases.moveTo(MigrationPhase.DUAL_WRITE_READ_NEW)).isEqualTo(MigrationPhase.DUAL_WRITE_READ_NEW);
        // Rollback stays one step, because legacy is still being written.
        assertThat(phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY))
                .isEqualTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
    }
}
