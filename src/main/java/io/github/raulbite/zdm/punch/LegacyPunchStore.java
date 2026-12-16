package io.github.raulbite.zdm.punch;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** punch_legacy: local wall-clock time + zone, one-letter type. */
@Repository
class LegacyPunchStore implements PunchStore {

    private final JdbcTemplate jdbc;

    LegacyPunchStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void upsert(long id, PunchRequest p) {
        LocalDateTime local = LocalDateTime.ofInstant(p.punchedAt(), p.siteZone());
        jdbc.update("""
                INSERT INTO punch_legacy (id, employee_code, punch_time, site_tz, punch_type)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (id) DO UPDATE SET employee_code = EXCLUDED.employee_code,
                    punch_time = EXCLUDED.punch_time, site_tz = EXCLUDED.site_tz, punch_type = EXCLUDED.punch_type
                """, id, p.employeeCode(), Timestamp.valueOf(local), p.siteZone().getId(), p.type().legacyCode());
    }

    @Override
    public void delete(long id) {
        jdbc.update("DELETE FROM punch_legacy WHERE id = ?", id);
    }

    /** True if the row exists; locks it until the transaction ends so a correction cannot race a delete. */
    boolean lockIfExists(long id) {
        return !jdbc.queryForList("SELECT 1 FROM punch_legacy WHERE id = ? FOR UPDATE", Integer.class, id).isEmpty();
    }

    @Override
    public Optional<Punch> find(long id) {
        return jdbc.query("SELECT * FROM punch_legacy WHERE id = ?", this::map, id).stream().findFirst();
    }

    @Override
    public List<Punch> findByEmployee(String employeeCode, int limit) {
        return jdbc.query("SELECT * FROM punch_legacy WHERE employee_code = ? ORDER BY punch_time DESC LIMIT ?",
                this::map, employeeCode, limit);
    }

    /**
     * Resolves a local time the way Postgres does in the backfill, so a punch reads the same
     * before and after cutover. In the repeated autumn hour that means the later, standard-time
     * instant; Java's default would pick the earlier one. Times skipped in spring move forward
     * by the gap in both.
     */
    static Instant toInstant(LocalDateTime local, ZoneId zone) {
        return local.atZone(zone).withLaterOffsetAtOverlap().toInstant();
    }

    private Punch map(ResultSet rs, int row) throws SQLException {
        ZoneId zone = ZoneId.of(rs.getString("site_tz"));
        return new Punch(
                rs.getLong("id"),
                rs.getString("employee_code"),
                toInstant(rs.getTimestamp("punch_time").toLocalDateTime(), zone),
                zone,
                PunchType.fromLegacy(rs.getString("punch_type")));
    }
}
