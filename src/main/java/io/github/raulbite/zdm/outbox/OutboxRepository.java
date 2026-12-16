package io.github.raulbite.zdm.outbox;

import io.github.raulbite.zdm.punch.PunchRequest;
import java.sql.Timestamp;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** punch_outbox in the application's own database, written in the same transaction as legacy. */
@Repository
@ConditionalOnProperty(name = "zdm.target.mode", havingValue = "outbox")
class OutboxRepository {

    private final JdbcTemplate jdbc;

    OutboxRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    void enqueueUpsert(long punchId, PunchRequest p) {
        jdbc.update("""
                INSERT INTO punch_outbox (punch_id, op, employee_code, punched_at, site_zone, punch_type)
                VALUES (?, 'UPSERT', ?, ?, ?, ?)
                """, punchId, p.employeeCode(), Timestamp.from(p.punchedAt()), p.siteZone().getId(), p.type().name());
    }

    void enqueueDelete(long punchId) {
        jdbc.update("INSERT INTO punch_outbox (punch_id, op) VALUES (?, 'DELETE')", punchId);
    }

    /** The oldest changes first. Only the relay holding the relay lock calls this. */
    List<OutboxEvent> next(int limit) {
        return jdbc.query("""
                SELECT seq, punch_id, op, employee_code, punched_at, site_zone, punch_type
                FROM punch_outbox ORDER BY seq LIMIT ?
                """, (rs, i) -> new OutboxEvent(rs.getLong("seq"), rs.getLong("punch_id"), rs.getString("op"),
                rs.getString("employee_code"), rs.getTimestamp("punched_at"), rs.getString("site_zone"),
                rs.getString("punch_type")), limit);
    }

    /**
     * Deletes by explicit seq, never "seq <= last": sequence values are handed out before
     * commit, so a lower seq can still be in flight when a higher one is visible.
     */
    void delete(List<OutboxEvent> events) {
        Long[] seqs = events.stream().map(OutboxEvent::seq).toArray(Long[]::new);
        jdbc.update(con -> {
            var ps = con.prepareStatement("DELETE FROM punch_outbox WHERE seq = ANY (?)");
            ps.setArray(1, con.createArrayOf("bigint", seqs));
            return ps;
        });
    }

    long backlog() {
        return jdbc.queryForObject("SELECT count(*) FROM punch_outbox", Long.class);
    }

    boolean pendingBetween(long startId, long endId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM punch_outbox WHERE punch_id BETWEEN ? AND ?)",
                Boolean.class, startId, endId));
    }
}
