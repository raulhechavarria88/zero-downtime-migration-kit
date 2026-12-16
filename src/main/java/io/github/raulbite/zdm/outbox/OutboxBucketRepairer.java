package io.github.raulbite.zdm.outbox;

import io.github.raulbite.zdm.batch.BucketRepairer;
import io.github.raulbite.zdm.batch.NormalizedSql;
import io.github.raulbite.zdm.target.TargetDatabase;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Tables in two databases: compare row fingerprints in memory, one bucket at a time, and queue
 * the fixes through the outbox so they stay in order with live writes. Rows that still have a
 * change in flight are skipped; that change is newer than anything the repair could send.
 */
@Component
@ConditionalOnProperty(name = "zdm.target.mode", havingValue = "outbox")
class OutboxBucketRepairer implements BucketRepairer {

    private final JdbcTemplate appDb;
    private final TargetDatabase target;
    private final OutboxRepository outbox;

    OutboxBucketRepairer(JdbcTemplate appDb, TargetDatabase target, OutboxRepository outbox) {
        this.appDb = appDb;
        this.target = target;
        this.outbox = outbox;
    }

    @Override
    public int repair(long start, long end) {
        // Hold the legacy rows still for the length of the repair transaction.
        Map<Long, String> legacy = fingerprints(appDb,
                "SELECT l.id, " + NormalizedSql.legacyFingerprint("l")
                        + " FROM punch_legacy l WHERE l.id BETWEEN ? AND ? FOR SHARE", start, end);
        Map<Long, String> current = fingerprints(target.jdbc(),
                "SELECT t.id, " + NormalizedSql.targetFingerprint("t")
                        + " FROM punch t WHERE t.id BETWEEN ? AND ?", start, end);
        Set<Long> inFlight = new HashSet<>(appDb.queryForList(
                "SELECT DISTINCT punch_id FROM punch_outbox WHERE punch_id BETWEEN ? AND ?", Long.class, start, end));

        int queued = 0;
        for (Map.Entry<Long, String> row : legacy.entrySet()) {
            long id = row.getKey();
            if (!inFlight.contains(id) && !Objects.equals(row.getValue(), current.get(id))) {
                appDb.update("INSERT INTO punch_outbox (punch_id, op, employee_code, punched_at, site_zone, punch_type) "
                        + "SELECT l.id, 'UPSERT', " + NormalizedSql.legacyValues("l")
                        + " FROM punch_legacy l WHERE l.id = ?", id);
                queued++;
            }
        }
        for (long id : current.keySet()) {
            if (!legacy.containsKey(id) && !inFlight.contains(id)) {
                outbox.enqueueDelete(id);
                queued++;
            }
        }
        return queued;
    }

    private static Map<Long, String> fingerprints(JdbcTemplate jdbc, String sql, long start, long end) {
        Map<Long, String> rows = new HashMap<>();
        jdbc.query(sql, rs -> {
            rows.put(rs.getLong(1), rs.getString(2));
        }, start, end);
        return rows;
    }
}
