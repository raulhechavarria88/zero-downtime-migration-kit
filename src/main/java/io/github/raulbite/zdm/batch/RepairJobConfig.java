package io.github.raulbite.zdm.batch;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.support.ListItemReader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Re-copies the buckets a reconciliation run flagged, one bucket per transaction, with legacy
 * as the source of truth. Only rows that differ are touched, so punches the new table already
 * holds correctly (including exact instants legacy cannot express) are left alone.
 */
@Configuration
class RepairJobConfig {

    record Bucket(long start, long end) {}

    @Bean
    Job repairJob(JobRepository jobs, Step repairStep, ClusterJobLock lock) {
        return new JobBuilder("repairJob", jobs).listener(lock).start(repairStep).build();
    }

    @Bean
    Step repairStep(JobRepository jobs, PlatformTransactionManager tx, ListItemReader<Bucket> mismatchedBuckets,
                    JdbcTemplate jdbc, MeterRegistry meters) {
        return new StepBuilder("repairStep", jobs)
                .<Bucket, Bucket>chunk(1)
                .transactionManager(tx)
                .reader(mismatchedBuckets)
                .writer(chunk -> chunk.forEach(bucket ->
                        meters.counter("zdm.repair.rows").increment(repair(jdbc, bucket))))
                .build();
    }

    @Bean
    @StepScope
    ListItemReader<Bucket> mismatchedBuckets(JdbcTemplate jdbc, @Value("#{jobParameters['runId']}") Long runId) {
        List<Bucket> buckets = jdbc.query(
                "SELECT bucket_start, bucket_end FROM reconciliation_result WHERE run_id = ? AND NOT matches "
                        + "ORDER BY bucket_start",
                (rs, i) -> new Bucket(rs.getLong(1), rs.getLong(2)), runId);
        return new ListItemReader<>(buckets);
    }

    /**
     * Locks the bucket's legacy rows first, so dual-writes to them wait until the repair commits
     * and then apply to both tables. Returns the number of target rows changed.
     */
    static int repair(JdbcTemplate jdbc, Bucket b) {
        jdbc.queryForList("SELECT id FROM punch_legacy WHERE id BETWEEN ? AND ? FOR SHARE",
                Long.class, b.start(), b.end());
        int copied = jdbc.update("INSERT INTO punch (id, employee_code, punched_at, site_zone, punch_type) "
                + "SELECT " + NormalizedSql.legacySelect("l") + " FROM punch_legacy l "
                + "WHERE l.id BETWEEN ? AND ? AND NOT EXISTS ("
                + "  SELECT 1 FROM punch t WHERE t.id = l.id AND "
                + NormalizedSql.targetFingerprint("t") + " = " + NormalizedSql.legacyFingerprint("l") + ") "
                + "ON CONFLICT (id) DO UPDATE SET employee_code = EXCLUDED.employee_code, "
                + "punched_at = EXCLUDED.punched_at, site_zone = EXCLUDED.site_zone, punch_type = EXCLUDED.punch_type",
                b.start(), b.end());
        int orphans = jdbc.update("DELETE FROM punch t WHERE t.id BETWEEN ? AND ? "
                + "AND NOT EXISTS (SELECT 1 FROM punch_legacy l WHERE l.id = t.id)", b.start(), b.end());
        return copied + orphans;
    }
}
