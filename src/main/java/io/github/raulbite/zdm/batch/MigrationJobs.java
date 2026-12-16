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
 * Starts, resumes and stops the migration jobs from the admin API. Jobs run asynchronously;
 * callers get an execution id back and poll {@link #find(long)}.
 */
@Service
public class MigrationJobs {

    private final JobOperator operator;
    private final JobRepository repository;
    private final Job backfillJob;
    private final Job reconciliationJob;
    private final Job repairJob;
    private final ReconciliationRepository reconciliation;
    private final PhaseService phases;
    private final StopRequests stops;

    public MigrationJobs(JobOperator operator, JobRepository repository, StopRequests stops,
                         @Qualifier("backfillJob") Job backfillJob,
                         @Qualifier("reconciliationJob") Job reconciliationJob,
                         @Qualifier("repairJob") Job repairJob,
                         ReconciliationRepository reconciliation,
                         @Lazy PhaseService phases) {
        this.operator = operator;
        this.repository = repository;
        this.backfillJob = backfillJob;
        this.reconciliationJob = reconciliationJob;
        this.repairJob = repairJob;
        this.reconciliation = reconciliation;
        this.phases = phases;
        this.stops = stops;
    }

    /**
     * Starts the backfill, or resumes the last one from its last committed chunk if it failed
     * or was stopped. Refused unless dual-write is on: rows written after the copy would
     * otherwise exist only in legacy.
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
            if (previous.getStatus() == BatchStatus.FAILED || previous.getStatus() == BatchStatus.STOPPED) {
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

    /**
     * Re-copies the buckets that a finished reconciliation run flagged. Only while reads still
     * come from legacy, which is the source of truth for the copy. Run a new reconciliation
     * afterwards: the cutover gate looks at the latest run, not at the repair.
     */
    public JobView startRepair(long runId) throws Exception {
        if (phases.current() != MigrationPhase.DUAL_WRITE_READ_LEGACY) {
            throw new IllegalPhaseChangeException("repair only runs in DUAL_WRITE_READ_LEGACY");
        }
        ReconciliationRepository.RunSummary run = reconciliation.summary(runId)
                .orElseThrow(() -> new JobConflictException("no reconciliation run " + runId));
        if (!"COMPLETED".equals(run.status())) {
            throw new JobConflictException("reconciliation run " + runId + " did not complete");
        }
        Optional<JobExecution> last = lastExecution(repairJob.getName());
        if (last.isPresent() && last.get().isRunning()) {
            throw new JobConflictException("repair is already running as execution " + last.get().getId());
        }
        var params = new JobParametersBuilder()
                .addLong("runId", runId)
                .addLong("startedAt", System.currentTimeMillis())
                .toJobParameters();
        return JobView.of(operator.start(repairJob, params));
    }

    public Optional<JobView> find(long executionId) {
        return Optional.ofNullable(repository.getJobExecution(executionId)).map(JobView::of);
    }

    /** Asks a running job to stop after its current chunk. Poll the execution to see it end STOPPED. */
    public JobView stop(long executionId) {
        JobExecution execution = Optional.ofNullable(repository.getJobExecution(executionId))
                .orElseThrow(() -> new JobConflictException("no job execution " + executionId));
        if (!execution.isRunning()) {
            throw new JobConflictException("job execution " + executionId + " is not running");
        }
        stops.request(executionId);
        return JobView.of(execution);
    }

    private Optional<JobExecution> lastExecution(String jobName) {
        JobInstance instance = repository.getLastJobInstance(jobName);
        return Optional.ofNullable(instance).map(repository::getLastJobExecution);
    }

    private static JobParameters newRun(String key) {
        return new JobParametersBuilder().addLong(key, System.currentTimeMillis()).toJobParameters();
    }
}
