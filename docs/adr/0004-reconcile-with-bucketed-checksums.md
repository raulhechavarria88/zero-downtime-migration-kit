# 4. Reconcile with per-bucket counts and checksums

Status: accepted

## Context

Cutover must not happen on trust. Comparing every row pair is slow and hard to run against
live tables; comparing only counts misses changed rows.

## Decision

Split the id space into buckets (10,000 ids by default). For each bucket compare the row
count and an md5 over the rows normalized to one text form. `NormalizedSql` is the only
definition of that form and is shared with the backfill and the repair job.

## Consequences

- A mismatch points at a bucket small enough to inspect, and the repair job re-copies only
  rows that differ inside flagged buckets.
- The cutover gate trusts only the most recently started run, and only if it finished:
  a run in progress or one that died halfway has checked only part of the data.
- A row changed after its bucket was checked can make a clean run go stale. In the
  dual-write phases that cannot introduce a difference, because every write goes to both.
