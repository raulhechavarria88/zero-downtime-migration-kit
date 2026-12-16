package io.github.raulbite.zdm.batch;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Both tables in one database: compare and fix in SQL, inside one transaction. */
@Component
@ConditionalOnProperty(name = "zdm.target.mode", havingValue = "same-database", matchIfMissing = true)
class SameDatabaseBucketRepairer implements BucketRepairer {

    private final JdbcTemplate jdbc;

    SameDatabaseBucketRepairer(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /**
     * Locks the bucket's legacy rows first, so dual-writes to them wait until the repair commits
     * and then apply to both tables.
     */
    @Override
    public int repair(long start, long end) {
        jdbc.queryForList("SELECT id FROM punch_legacy WHERE id BETWEEN ? AND ? FOR SHARE", Long.class, start, end);
        int copied = jdbc.update("INSERT INTO punch (id, employee_code, punched_at, site_zone, punch_type) "
                + "SELECT " + NormalizedSql.legacySelect("l") + " FROM punch_legacy l "
                + "WHERE l.id BETWEEN ? AND ? AND NOT EXISTS ("
                + "  SELECT 1 FROM punch t WHERE t.id = l.id AND "
                + NormalizedSql.targetFingerprint("t") + " = " + NormalizedSql.legacyFingerprint("l") + ") "
                + "ON CONFLICT (id) DO UPDATE SET employee_code = EXCLUDED.employee_code, "
                + "punched_at = EXCLUDED.punched_at, site_zone = EXCLUDED.site_zone, punch_type = EXCLUDED.punch_type",
                start, end);
        int orphans = jdbc.update("DELETE FROM punch t WHERE t.id BETWEEN ? AND ? "
                + "AND NOT EXISTS (SELECT 1 FROM punch_legacy l WHERE l.id = t.id)", start, end);
        return copied + orphans;
    }
}
