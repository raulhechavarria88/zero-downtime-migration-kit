-- The target database in outbox mode. source_seq is the outbox seq of the change last
-- applied, so a change delivered twice, or late, can never overwrite a newer one.
CREATE TABLE punch (
    id            BIGINT       PRIMARY KEY,
    employee_code VARCHAR(32)  NOT NULL,
    punched_at    TIMESTAMPTZ  NOT NULL,
    site_zone     VARCHAR(64)  NOT NULL,
    punch_type    VARCHAR(8)   NOT NULL CHECK (punch_type IN ('IN', 'OUT')),
    source_seq    BIGINT       NOT NULL DEFAULT 0
);

CREATE INDEX punch_employee_idx ON punch (employee_code, punched_at);
