package io.github.raulbite.zdm.batch;

import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.phase.PhaseService;
import io.github.raulbite.zdm.phase.IllegalPhaseChangeException;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

/** Starts the migration jobs from the admin API, refusing when the phase makes them unsafe. */
@Service
public class MigrationJobs {

    private final JobOperator operator;
    private final Job backfillJob;
    private final Job reconciliationJob;
    private final PhaseService phases;

    public MigrationJobs(JobOperator operator,
                         @Qualifier("backfillJob") Job backfillJob,
                         @Qualifier("reconciliationJob") Job reconciliationJob,
                         @Lazy PhaseService phases) {
        this.operator = operator;
        this.backfillJob = backfillJob;
        this.reconciliationJob = reconciliationJob;
        this.phases = phases;
    }

    public BatchStatus runBackfill() throws Exception {
        // Backfilling before dual-write is on would leave a gap: rows written after the copy
        // would exist only in legacy.
        if (phases.current() != MigrationPhase.DUAL_WRITE_READ_LEGACY) {
            throw new IllegalPhaseChangeException("backfill only runs in DUAL_WRITE_READ_LEGACY");
        }
        var params = new JobParametersBuilder().addLong("startedAt", System.currentTimeMillis()).toJobParameters();
        return operator.start(backfillJob, params).getStatus();
    }

    public long runReconciliation() throws Exception {
        long runId = System.currentTimeMillis();
        var params = new JobParametersBuilder().addLong("runId", runId).toJobParameters();
        JobExecution execution = operator.start(reconciliationJob, params);
        if (execution.getStatus() != BatchStatus.COMPLETED) {
            throw new IllegalStateException("reconciliation job ended " + execution.getStatus());
        }
        return runId;
    }
}
