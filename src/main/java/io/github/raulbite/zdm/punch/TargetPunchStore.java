package io.github.raulbite.zdm.punch;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import io.github.raulbite.zdm.target.TargetDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** punch: an instant (timestamptz) and a spelled-out type. */
@Repository
class TargetPunchStore implements PunchStore {

    private final JdbcTemplate jdbc;

    TargetPunchStore(TargetDatabase target) { this.jdbc = target.jdbc(); }

    @Override
    public void upsert(long id, PunchRequest p) {
        jdbc.update("""
                INSERT INTO punch (id, employee_code, punched_at, site_zone, punch_type)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (id) DO UPDATE SET employee_code = EXCLUDED.employee_code,
                    punched_at = EXCLUDED.punched_at, site_zone = EXCLUDED.site_zone, punch_type = EXCLUDED.punch_type
                """, id, p.employeeCode(), Timestamp.from(p.punchedAt()), p.siteZone().getId(), p.type().name());
    }

    @Override
    public void delete(long id) {
        jdbc.update("DELETE FROM punch WHERE id = ?", id);
    }

    /** One atomic statement, so a concurrent delete either wins outright or finds the corrected row. */
    boolean updateIfExists(long id, PunchRequest p) {
        return jdbc.update("""
                UPDATE punch SET employee_code = ?, punched_at = ?, site_zone = ?, punch_type = ?
                WHERE id = ?
                """, p.employeeCode(), Timestamp.from(p.punchedAt()), p.siteZone().getId(), p.type().name(), id) > 0;
    }

    @Override
    public Optional<Punch> find(long id) {
        return jdbc.query("SELECT * FROM punch WHERE id = ?", this::map, id).stream().findFirst();
    }

    @Override
    public List<Punch> findByEmployee(String employeeCode, int limit) {
        return jdbc.query("SELECT * FROM punch WHERE employee_code = ? ORDER BY punched_at DESC LIMIT ?",
                this::map, employeeCode, limit);
    }

    private Punch map(ResultSet rs, int row) throws SQLException {
        return new Punch(
                rs.getLong("id"),
                rs.getString("employee_code"),
                rs.getTimestamp("punched_at").toInstant(),
                ZoneId.of(rs.getString("site_zone")),
                PunchType.valueOf(rs.getString("punch_type")));
    }
}
