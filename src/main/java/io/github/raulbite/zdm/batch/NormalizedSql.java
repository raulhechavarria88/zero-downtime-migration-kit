package io.github.raulbite.zdm.batch;

/**
 * The single definition of "the same punch" in both shapes. Backfill and reconciliation both
 * use these expressions, so the comparison can never drift from the conversion.
 */
final class NormalizedSql {

    private NormalizedSql() {}

    /** Legacy row converted to the target shape. */
    static final String LEGACY_SELECT = """
            id,
            employee_code,
            (punch_time AT TIME ZONE site_tz) AS punched_at,
            site_tz AS site_zone,
            CASE punch_type WHEN 'I' THEN 'IN' WHEN 'O' THEN 'OUT' END AS punch_type
            """;

    /**
     * One text line per row; hashed per bucket.
     *
     * <p>Time is compared as local wall-clock time at the site, the most legacy can express.
     * Comparing instants would flag every dual-written punch in the repeated autumn hour:
     * the new table holds the exact instant, legacy only "01:30", which Postgres reads as
     * standard time. Both tables agree as far as legacy can tell, so that is what we check.
     * The fixed to_char format keeps the text independent of session DateStyle.
     */
    static final String LEGACY_FINGERPRINT = """
            concat_ws('|', id, employee_code,
                      to_char(punch_time, 'YYYY-MM-DD"T"HH24:MI:SS.US'),
                      site_tz,
                      CASE punch_type WHEN 'I' THEN 'IN' WHEN 'O' THEN 'OUT' END)
            """;

    static final String TARGET_FINGERPRINT = """
            concat_ws('|', id, employee_code,
                      to_char(punched_at AT TIME ZONE site_zone, 'YYYY-MM-DD"T"HH24:MI:SS.US'),
                      site_zone,
                      punch_type)
            """;
}
