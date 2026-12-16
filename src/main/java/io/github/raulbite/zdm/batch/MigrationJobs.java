package io.github.raulbite.zdm.batch;

import io.github.raulbite.zdm.phase.IllegalPhaseChangeException;
import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.phase.PhaseService;
import java.util.Optional;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

/**
 * Starts and resumes the migration jobs from the admin API. Jobs run asynchronously;
 * callers get an execution id back and poll {@link #find(long)}.
 */
@Service
public class MigrationJobs {

    private final JobOperator operator;
    private final JobRepository repository;
    private final Job backfillJob;
    private final Job reconciliationJob;
    private final PhaseService phases;

    public MigrationJobs(JobOperator operator, JobRepository repository,
                         @Qualifier("backfillJob") Job backfillJob,
                         @Qualifier("reconciliationJob") Job reconciliationJob,
                         @Lazy PhaseService phases) {
        this.operator = operator;
        this.repository = repository;
        this.backfillJob = backfillJob;
        this.reconciliationJob = reconciliationJob;
        this.phases = phases;
    }

    /**
     * Starts the backfill, or resumes the last one from its last committed chunk if it failed.
     * Refused unless dual-write is on: rows written after the copy would otherwise exist only
     * in legacy.
     */
    public JobView startBackfill() throws Exception {
        if (phases.current() != MigrationPhase.DUAL_WRITE_READ_LEGACY) {
            throw new IllegalPhaseChangeException("backfill only runs in DUAL_WRITE_READ_LEGACY");
        }
        Optional<JobExecution> last = lastExecution(backfillJob.getName());
        if (last.isPresent()) {
            JobExecution previous = last.get();
            if (previous.isRunning()) {
                throw new JobConflictException("backfill is already running as execution " + previous.getId());
            }
            if (previous.getStatus() == BatchStatus.FAILED) {
                return JobView.of(operator.restart(previous));
            }
        }
        return JobView.of(operator.start(backfillJob, newRun("startedAt")));
    }

    public JobView startReconciliation() throws Exception {
        Optional<JobExecution> last = lastExecution(reconciliationJob.getName());
        if (last.isPresent() && last.get().isRunning()) {
            throw new JobConflictException("reconciliation is already running as execution " + last.get().getId());
        }
        return JobView.of(operator.start(reconciliationJob, newRun("runId")));
    }

    public Optional<JobView> find(long executionId) {
        return Optional.ofNullable(repository.getJobExecution(executionId)).map(JobView::of);
    }

    private Optional<JobExecution> lastExecution(String jobName) {
        JobInstance instance = repository.getLastJobInstance(jobName);
        return Optional.ofNullable(instance).map(repository::getLastJobExecution);
    }

    private static JobParameters newRun(String key) {
        return new JobParametersBuilder().addLong(key, System.currentTimeMillis()).toJobParameters();
    }
}
