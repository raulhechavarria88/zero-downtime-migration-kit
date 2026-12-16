package io.github.raulbite.zdm.batch;

/**
 * The single definition of "the same punch" in both shapes. Backfill, reconciliation and
 * repair all use these expressions, so the comparison can never drift from the conversion.
 * Each takes the table alias to qualify columns with, since both tables share column names.
 */
public final class NormalizedSql {

    private NormalizedSql() {}

    /** Legacy row converted to the target shape, in the target's column order. */
    public static String legacySelect(String l) {
        return l + ".id, " + legacyValues(l);
    }

    /** The converted columns without the id: employee_code, punched_at, site_zone, punch_type. */
    public static String legacyValues(String l) {
        return """
                %1$s.employee_code,
                (%1$s.punch_time AT TIME ZONE %1$s.site_tz) AS punched_at,
                %1$s.site_tz AS site_zone,
                CASE %1$s.punch_type WHEN 'I' THEN 'IN' WHEN 'O' THEN 'OUT' END AS punch_type
                """.formatted(l);
    }

    /**
     * One text line per row; hashed per bucket.
     *
     * <p>Time is compared as local wall-clock time at the site, the most legacy can express.
     * Comparing instants would flag every dual-written punch in the repeated autumn hour:
     * the new table holds the exact instant, legacy only "01:30", which Postgres reads as
     * standard time. Both tables agree as far as legacy can tell, so that is what we check.
     * The fixed to_char format keeps the text independent of session DateStyle.
     */
    public static String legacyFingerprint(String l) {
        return """
                concat_ws('|', %1$s.id, %1$s.employee_code,
                          to_char(%1$s.punch_time, 'YYYY-MM-DD"T"HH24:MI:SS.US'),
                          %1$s.site_tz,
                          CASE %1$s.punch_type WHEN 'I' THEN 'IN' WHEN 'O' THEN 'OUT' END)
                """.formatted(l);
    }

    public static String targetFingerprint(String t) {
        return """
                concat_ws('|', %1$s.id, %1$s.employee_code,
                          to_char(%1$s.punched_at AT TIME ZONE %1$s.site_zone, 'YYYY-MM-DD"T"HH24:MI:SS.US'),
                          %1$s.site_zone,
                          %1$s.punch_type)
                """.formatted(t);
    }
}
