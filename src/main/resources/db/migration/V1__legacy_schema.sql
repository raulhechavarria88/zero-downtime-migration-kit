-- The "before" world: punches stored as local wall-clock time plus a site time zone,
-- with a one-letter punch type. This is the shape we are migrating away from.
CREATE TABLE punch_legacy (
    id            BIGSERIAL PRIMARY KEY,
    employee_code VARCHAR(32)  NOT NULL,
    punch_time    TIMESTAMP    NOT NULL,   -- local time at the site, no offset
    site_tz       VARCHAR(64)  NOT NULL,   -- IANA zone, e.g. America/New_York
    punch_type    CHAR(1)      NOT NULL CHECK (punch_type IN ('I', 'O'))
);

CREATE INDEX punch_legacy_employee_idx ON punch_legacy (employee_code, punch_time);
