package io.github.raulbite.zdm;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raulbite.zdm.batch.MigrationJobs;
import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.phase.PhaseService;
import io.github.raulbite.zdm.support.Jobs;
import io.github.raulbite.zdm.support.PostgresIntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MetricsIT extends PostgresIntegrationTest {

    @Autowired MeterRegistry meters;
    @Autowired PhaseService phases;
    @Autowired MigrationJobs jobs;

    @Test
    void exposesPhaseBackfillProgressAndReconciliationResult() throws Exception {
        assertThat(phaseGauge(MigrationPhase.LEGACY_ONLY)).isEqualTo(1);
        assertThat(meters.get("zdm.reconcile.mismatched.buckets").gauge().value()).isEqualTo(-1);

        seedLegacy(1_500);
        phases.moveTo(MigrationPhase.DUAL_WRITE_READ_LEGACY);
        double before = meters.counter("zdm.backfill.rows").count();
        Jobs.await(jobs, jobs.startBackfill(), Duration.ofMinutes(1));
        Jobs.await(jobs, jobs.startReconciliation(), Duration.ofMinutes(1));

        assertThat(phaseGauge(MigrationPhase.LEGACY_ONLY)).isZero();
        assertThat(phaseGauge(MigrationPhase.DUAL_WRITE_READ_LEGACY)).isEqualTo(1);
        assertThat(meters.counter("zdm.backfill.rows").count() - before).isEqualTo(1_500);
        assertThat(meters.get("zdm.reconcile.mismatched.buckets").gauge().value()).isZero();
    }

    private double phaseGauge(MigrationPhase phase) {
        return meters.get("zdm.migration.phase").tag("phase", phase.name()).gauge().value();
    }
}
