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

    /** One text line per row; hashed per bucket. Epoch seconds avoid any session time zone effects. */
    static final String LEGACY_FINGERPRINT = """
            concat_ws('|', id, employee_code,
                      extract(epoch FROM (punch_time AT TIME ZONE site_tz)),
                      site_tz,
                      CASE punch_type WHEN 'I' THEN 'IN' WHEN 'O' THEN 'OUT' END)
            """;

    static final String TARGET_FINGERPRINT = """
            concat_ws('|', id, employee_code, extract(epoch FROM punched_at), site_zone, punch_type)
            """;
}
