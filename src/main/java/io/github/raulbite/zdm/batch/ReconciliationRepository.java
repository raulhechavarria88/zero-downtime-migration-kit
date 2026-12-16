package io.github.raulbite.zdm.batch;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ReconciliationRepository {

    public record BucketResult(long runId, long bucketStart, long bucketEnd, long legacyCount, long targetCount,
                               String legacyHash, String targetHash, boolean matches) {}

    public record RunSummary(long runId, String status, int buckets, int mismatchedBuckets, long legacyRows, long targetRows,
                             List<Long> mismatchedBucketStarts) {
        public boolean clean() { return "COMPLETED".equals(status) && buckets > 0 && mismatchedBuckets == 0; }
    }

    private final JdbcTemplate jdbc;

    public ReconciliationRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    void save(BucketResult r) {
        jdbc.update("""
                INSERT INTO reconciliation_result
                    (run_id, bucket_start, bucket_end, legacy_count, target_count, legacy_hash, target_hash, matches)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, r.runId(), r.bucketStart(), r.bucketEnd(), r.legacyCount(), r.targetCount(),
                r.legacyHash(), r.targetHash(), r.matches());
    }

    public Optional<RunSummary> summary(long runId) {
        List<String> status = jdbc.queryForList(
                "SELECT status FROM reconciliation_run WHERE run_id = ?", String.class, runId);
        if (status.isEmpty()) {
            return Optional.empty();
        }
        List<Long> bad = jdbc.queryForList(
                "SELECT bucket_start FROM reconciliation_result WHERE run_id = ? AND NOT matches ORDER BY 1",
                Long.class, runId);
        return Optional.ofNullable(jdbc.queryForObject("""
                SELECT count(*) AS buckets, coalesce(sum(legacy_count), 0) AS l, coalesce(sum(target_count), 0) AS t
                FROM reconciliation_result WHERE run_id = ?
                """, (rs, i) -> new RunSummary(runId, status.getFirst(), rs.getInt("buckets"), bad.size(),
                rs.getLong("l"), rs.getLong("t"), bad.stream().limit(50).toList()), runId));
    }

    /**
     * The cutover gate: the most recently started run must have finished and found no
     * mismatch. A newer run that is still going, or failed, blocks cutover until it is redone.
     */
    public boolean latestRunIsClean() {
        List<Long> latest = jdbc.queryForList(
                "SELECT run_id FROM reconciliation_run ORDER BY started_at DESC, run_id DESC LIMIT 1", Long.class);
        return !latest.isEmpty() && summary(latest.getFirst()).map(RunSummary::clean).orElse(false);
    }
}
