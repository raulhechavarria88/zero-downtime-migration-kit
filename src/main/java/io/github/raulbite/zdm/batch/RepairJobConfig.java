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
                    BucketRepairer repairer, MeterRegistry meters) {
        return new StepBuilder("repairStep", jobs)
                .<Bucket, Bucket>chunk(1)
                .transactionManager(tx)
                .reader(mismatchedBuckets)
                .writer(chunk -> chunk.forEach(bucket ->
                        meters.counter("zdm.repair.rows").increment(repairer.repair(bucket.start(), bucket.end()))))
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
}
