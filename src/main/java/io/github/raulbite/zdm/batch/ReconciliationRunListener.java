package io.github.raulbite.zdm.batch;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Records each reconciliation run so the cutover gate can tell finished runs from partial ones. */
@Component
class ReconciliationRunListener implements JobExecutionListener {

    private final JdbcTemplate jdbc;

    ReconciliationRunListener(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void beforeJob(JobExecution execution) {
        jdbc.update("INSERT INTO reconciliation_run (run_id) VALUES (?)", execution.getJobParameters().getLong("runId"));
    }

    @Override
    public void afterJob(JobExecution execution) {
        String status = execution.getStatus() == BatchStatus.COMPLETED ? "COMPLETED" : "FAILED";
        jdbc.update("UPDATE reconciliation_run SET status = ?, finished_at = now() WHERE run_id = ?",
                status, execution.getJobParameters().getLong("runId"));
    }
}
