-- One row per reconciliation run. The cutover gate trusts only a run that finished:
-- a run still in progress, or one that failed halfway, may have checked only some buckets.
CREATE TABLE reconciliation_run (
    run_id        BIGINT      PRIMARY KEY,
    started_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at   TIMESTAMPTZ,
    status        VARCHAR(16) NOT NULL DEFAULT 'RUNNING'
);
