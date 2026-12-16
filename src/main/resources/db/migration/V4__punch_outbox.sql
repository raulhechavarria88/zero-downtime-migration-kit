-- Outbox mode only: changes bound for a target table in another database. Each dual-write
-- inserts one row here in the same transaction as the legacy write; the relay applies them
-- to the target in seq order and deletes them. Unused in same-database mode.
CREATE TABLE punch_outbox (
    seq           BIGSERIAL    PRIMARY KEY,
    punch_id      BIGINT       NOT NULL,
    op            VARCHAR(8)   NOT NULL CHECK (op IN ('UPSERT', 'BACKFILL', 'DELETE')),
    employee_code VARCHAR(32),
    punched_at    TIMESTAMPTZ,
    site_zone     VARCHAR(64),
    punch_type    VARCHAR(8),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Reconciliation asks "is anything still in flight for this id range?"
CREATE INDEX punch_outbox_punch_idx ON punch_outbox (punch_id);
