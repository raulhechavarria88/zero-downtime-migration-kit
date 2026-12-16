package io.github.raulbite.zdm.batch;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Finds legacy punches whose local time happened twice (the repeated hour when clocks fall
 * back). The backfill resolves them to standard time, the later of the two instants, but legacy
 * holds no record of which one was meant, so this list is for a person to review.
 *
 * <p>A local time L is ambiguous when the instant one hour before Postgres's reading of L still
 * shows as L. This covers one-hour shifts, which is every zone the demo uses; a zone with a
 * 30-minute shift would need the interval changed.
 */
@Repository
public class AmbiguousTimeReport {

    public record Report(long count, List<Long> sampleIds) {}

    private static final String AMBIGUOUS = """
            FROM punch_legacy
            WHERE ((punch_time AT TIME ZONE site_tz) - interval '1 hour') AT TIME ZONE site_tz = punch_time
            """;

    private final JdbcTemplate jdbc;

    AmbiguousTimeReport(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Report run() {
        long count = jdbc.queryForObject("SELECT count(*) " + AMBIGUOUS, Long.class);
        List<Long> ids = jdbc.queryForList("SELECT id " + AMBIGUOUS + " ORDER BY id LIMIT 50", Long.class);
        return new Report(count, ids);
    }
}
