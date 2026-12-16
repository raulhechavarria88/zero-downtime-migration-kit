package io.github.raulbite.zdm.batch;

import java.time.LocalDateTime;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.step.StepExecution;

/** What the admin API shows about a job execution. */
public record JobView(long executionId, String job, String status, String exitDescription,
                      long readCount, long writeCount, LocalDateTime startTime, LocalDateTime endTime) {

    static JobView of(JobExecution execution) {
        long read = 0;
        long written = 0;
        for (StepExecution step : execution.getStepExecutions()) {
            read += step.getReadCount();
            written += step.getWriteCount();
        }
        return new JobView(execution.getId(), execution.getJobInstance().getJobName(),
                execution.getStatus().name(), execution.getExitStatus().getExitDescription(),
                read, written, execution.getStartTime(), execution.getEndTime());
    }
}
