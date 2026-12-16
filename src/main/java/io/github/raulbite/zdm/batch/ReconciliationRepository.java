package io.github.raulbite.zdm.batch;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ReconciliationRepository {

    public record BucketResult(long runId, long bucketStart, long bucketEnd, long legacyCount, long targetCount,
                               String legacyHash, String targetHash, boolean matches) {}

    public record RunSummary(long runId, int buckets, int mismatchedBuckets, long legacyRows, long targetRows,
                             List<Long> mismatchedBucketStarts) {
        public boolean clean() { return buckets > 0 && mismatchedBuckets == 0; }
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

    public RunSummary summary(long runId) {
        List<Long> bad = jdbc.queryForList(
                "SELECT bucket_start FROM reconciliation_result WHERE run_id = ? AND NOT matches ORDER BY 1",
                Long.class, runId);
        return jdbc.queryForObject("""
                SELECT count(*) AS buckets, coalesce(sum(legacy_count), 0) AS l, coalesce(sum(target_count), 0) AS t
                FROM reconciliation_result WHERE run_id = ?
                """, (rs, i) -> new RunSummary(runId, rs.getInt("buckets"), bad.size(),
                rs.getLong("l"), rs.getLong("t"), bad.stream().limit(50).toList()), runId);
    }

    /** The cutover gate. Assumption: a run is only trusted if it is the latest one. */
    public boolean latestRunIsClean() {
        Long latest = jdbc.queryForObject("SELECT max(run_id) FROM reconciliation_result", Long.class);
        return latest != null && summary(latest).clean();
    }
}
