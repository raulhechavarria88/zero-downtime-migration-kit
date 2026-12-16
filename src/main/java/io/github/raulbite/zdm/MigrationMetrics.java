package io.github.raulbite.zdm;

import io.github.raulbite.zdm.phase.MigrationPhase;
import io.github.raulbite.zdm.phase.PhaseService;
import io.github.raulbite.zdm.target.PendingChanges;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Gauges for the migration dashboard. Each is read at scrape time; the queries hit small
 * tables or indexed lookups, so a 15 s scrape interval costs next to nothing.
 */
@Component
class MigrationMetrics {

    MigrationMetrics(MeterRegistry registry, PhaseService phases, JdbcTemplate jdbc, PendingChanges pending) {
        for (MigrationPhase phase : MigrationPhase.values()) {
            // One series per phase, 1 for the current one: easy to show as a state timeline.
            Gauge.builder("zdm.migration.phase", phases, p -> p.current() == phase ? 1 : 0)
                    .tag("phase", phase.name())
                    .description("1 for the phase this node currently routes by")
                    .register(registry);
        }
        Gauge.builder("zdm.outbox.backlog", pending, PendingChanges::backlog)
                .description("Changes waiting to be applied to the target (always 0 in same-database mode)")
                .register(registry);
        Gauge.builder("zdm.reconcile.mismatched.buckets", jdbc, MigrationMetrics::latestMismatches)
                .description("Mismatched buckets in the latest finished reconciliation run, -1 if none")
                .register(registry);
    }

    private static double latestMismatches(JdbcTemplate jdbc) {
        List<Long> latest = jdbc.queryForList("""
                SELECT count(r.*) FILTER (WHERE NOT r.matches)
                FROM reconciliation_run run LEFT JOIN reconciliation_result r ON r.run_id = run.run_id
                WHERE run.run_id = (SELECT run_id FROM reconciliation_run WHERE status = 'COMPLETED'
                                    ORDER BY started_at DESC LIMIT 1)
                GROUP BY run.run_id
                """, Long.class);
        return latest.isEmpty() ? -1 : latest.getFirst();
    }
}
