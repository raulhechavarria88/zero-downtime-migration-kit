package io.github.raulbite.zdm.phase;

import io.github.raulbite.zdm.batch.MigrationJobs;
import io.github.raulbite.zdm.batch.ReconciliationRepository;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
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

    @PostMapping("/backfill")
    public Map<String, Object> backfill() throws Exception {
        return Map.of("status", jobs.runBackfill());
    }

    @PostMapping("/reconcile")
    public ReconciliationRepository.RunSummary reconcile() throws Exception {
        long runId = jobs.runReconciliation();
        return reconciliation.summary(runId);
    }

    @ExceptionHandler(IllegalPhaseChangeException.class)
    public ProblemDetail conflict(IllegalPhaseChangeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }
}
