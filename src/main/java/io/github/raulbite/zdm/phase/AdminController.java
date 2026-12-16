package io.github.raulbite.zdm.phase;

import io.github.raulbite.zdm.batch.JobView;
import io.github.raulbite.zdm.batch.MigrationJobs;
import io.github.raulbite.zdm.batch.ReconciliationRepository;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/admin/migration")
public class AdminController {

    private final PhaseService phases;
    private final MigrationJobs jobs;
    private final ReconciliationRepository reconciliation;

    public AdminController(PhaseService phases, MigrationJobs jobs, ReconciliationRepository reconciliation) {
        this.phases = phases;
        this.jobs = jobs;
        this.reconciliation = reconciliation;
    }

    @GetMapping("/phase")
    public Map<String, Object> phase() {
        return Map.of("phase", phases.current());
    }

    @PutMapping("/phase/{next}")
    public Map<String, Object> move(@PathVariable MigrationPhase next) {
        return Map.of("phase", phases.moveTo(next));
    }

    /** Starts the backfill, or resumes a failed or stopped one. Poll the returned execution. */
    @PostMapping("/backfill")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public JobView backfill() throws Exception {
        return jobs.startBackfill();
    }

    /** Starts a reconciliation run. Its id is the runId job parameter; see /reconcile/{runId}. */
    @PostMapping("/reconcile")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public JobView reconcile() throws Exception {
        return jobs.startReconciliation();
    }

    @GetMapping("/reconcile/{runId}")
    public ResponseEntity<ReconciliationRepository.RunSummary> reconciliation(@PathVariable long runId) {
        return ResponseEntity.of(reconciliation.summary(runId));
    }

    /** Re-copies the buckets that reconciliation run {runId} found mismatched. */
    @PostMapping("/reconcile/{runId}/repair")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public JobView repair(@PathVariable long runId) throws Exception {
        return jobs.startRepair(runId);
    }

    @GetMapping("/jobs/{executionId}")
    public ResponseEntity<JobView> job(@PathVariable long executionId) {
        return ResponseEntity.of(jobs.find(executionId));
    }

    @PostMapping("/jobs/{executionId}/stop")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public JobView stop(@PathVariable long executionId) {
        return jobs.stop(executionId);
    }
}
