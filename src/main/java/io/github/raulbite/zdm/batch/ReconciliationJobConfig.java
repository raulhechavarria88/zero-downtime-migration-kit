package io.github.raulbite.zdm.batch;

import io.github.raulbite.zdm.ZdmProperties;
import io.github.raulbite.zdm.target.PendingChanges;
import io.github.raulbite.zdm.target.TargetDatabase;
import java.util.ArrayList;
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
 * Proves the two tables hold the same data before cutover. The id space is cut into buckets;
 * for each bucket we compare row counts and an md5 over the normalized rows. Cheap enough to
 * run against live tables, and a mismatch points at a bucket small enough to diff by hand.
 */
@Configuration
class ReconciliationJobConfig {

    record Bucket(long runId, long start, long end) {}

    @Bean
    Job reconciliationJob(JobRepository jobs, Step reconciliationStep, ReconciliationRunListener runs,
                          ClusterJobLock lock) {
        return new JobBuilder("reconciliationJob", jobs).listener(lock).listener(runs).start(reconciliationStep).build();
    }

    @Bean
    Step reconciliationStep(JobRepository jobs, PlatformTransactionManager tx,
                            ListItemReader<Bucket> bucketReader,
                            ReconciliationRepository results,
                            JdbcTemplate jdbc, TargetDatabase target, PendingChanges pending) {
        return new StepBuilder("reconciliationStep", jobs)
                .<Bucket, ReconciliationRepository.BucketResult>chunk(10)
                .transactionManager(tx)
                .reader(bucketReader)
                .processor(bucket -> compareSettled(jdbc, target.jdbc(), pending, bucket))
                .writer(chunk -> chunk.forEach(results::save))
                .build();
    }

    @Bean
    @StepScope
    ListItemReader<Bucket> bucketReader(JdbcTemplate jdbc, TargetDatabase target, ZdmProperties props,
                                        @Value("#{jobParameters['runId']}") Long runId) {
        Long legacyMax = jdbc.queryForObject("SELECT max(id) FROM punch_legacy", Long.class);
        Long targetMax = target.jdbc().queryForObject("SELECT max(id) FROM punch", Long.class);
        Long max = legacyMax == null ? targetMax : targetMax == null ? legacyMax : Math.max(legacyMax, targetMax);
        long size = props.reconcile().bucketSize();
        List<Bucket> buckets = new ArrayList<>();
        for (long start = 0; max != null && start <= max; start += size) {
            buckets.add(new Bucket(runId, start, start + size - 1));
        }
        return new ListItemReader<>(buckets);
    }

    /**
     * In outbox mode a bucket can differ only because a change is still on its way to the
     * target. Such a bucket is checked again, up to about five seconds, before it counts as a
     * mismatch. In same-database mode nothing is ever pending and this is a single compare.
     */
    static ReconciliationRepository.BucketResult compareSettled(JdbcTemplate legacyDb, JdbcTemplate targetDb,
                                                                PendingChanges pending, Bucket b)
            throws InterruptedException {
        ReconciliationRepository.BucketResult result = compare(legacyDb, targetDb, b);
        for (int attempt = 0; !result.matches() && attempt < 25 && pending.pendingBetween(b.start(), b.end()); attempt++) {
            Thread.sleep(200);
            result = compare(legacyDb, targetDb, b);
        }
        return result;
    }

    private static ReconciliationRepository.BucketResult compare(JdbcTemplate legacyDb, JdbcTemplate targetDb, Bucket b) {
        Side legacy = side(legacyDb, NormalizedSql.legacyFingerprint("l"), "punch_legacy l", b);
        Side target = side(targetDb, NormalizedSql.targetFingerprint("t"), "punch t", b);
        boolean matches = legacy.count == target.count && java.util.Objects.equals(legacy.hash, target.hash);
        return new ReconciliationRepository.BucketResult(
                b.runId(), b.start(), b.end(), legacy.count, target.count, legacy.hash, target.hash, matches);
    }

    private record Side(long count, String hash) {}

    private static Side side(JdbcTemplate jdbc, String fingerprint, String table, Bucket b) {
        return jdbc.queryForObject(
                "SELECT count(*) AS n, md5(string_agg(" + fingerprint + ", ',' ORDER BY id)) AS h FROM " + table
                        + " WHERE id BETWEEN ? AND ?",
                (rs, i) -> new Side(rs.getLong("n"), rs.getString("h")), b.start(), b.end());
    }
}
