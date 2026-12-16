-- EXPAND: add the new shape next to the old one. Nothing here breaks code that
-- only knows about punch_legacy, so it can run while the old version is serving.

-- One id sequence shared by both tables, so a punch keeps its id across the move.
ALTER SEQUENCE punch_legacy_id_seq OWNED BY NONE;
ALTER SEQUENCE punch_legacy_id_seq RENAME TO punch_id_seq;

CREATE TABLE punch (
    id            BIGINT       PRIMARY KEY DEFAULT nextval('punch_id_seq'),
    employee_code VARCHAR(32)  NOT NULL,
    punched_at    TIMESTAMPTZ  NOT NULL,   -- an instant, UTC on the wire
    site_zone     VARCHAR(64)  NOT NULL,
    punch_type    VARCHAR(8)   NOT NULL CHECK (punch_type IN ('IN', 'OUT'))
);

CREATE INDEX punch_employee_idx ON punch (employee_code, punched_at);

-- Single-row table that every node consults. Writers take a FOR SHARE lock on it,
-- and a phase change takes FOR UPDATE, so a switch waits for in-flight writes.
CREATE TABLE migration_state (
    name        VARCHAR(64) PRIMARY KEY,
    phase       VARCHAR(32) NOT NULL,
    changed_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO migration_state (name, phase) VALUES ('punch', 'LEGACY_ONLY');

-- Output of the reconciliation job, one row per id bucket per run.
CREATE TABLE reconciliation_result (
    run_id         BIGINT      NOT NULL,
    bucket_start   BIGINT      NOT NULL,
    bucket_end     BIGINT      NOT NULL,
    legacy_count   BIGINT      NOT NULL,
    target_count   BIGINT      NOT NULL,
    legacy_hash    VARCHAR(32),
    target_hash    VARCHAR(32),
    matches        BOOLEAN     NOT NULL,
    checked_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (run_id, bucket_start)
);
