# 3. Backfill re-reads each row under a share lock

Status: accepted

## Context

The backfill runs while live traffic writes both tables. A naive copy (read a page, insert
it) loses races: a punch deleted between the read and the insert comes back to life in
the new table, and a correction made in that window is overwritten with the old value.

## Decision

The reader pages only ids. The writer copies each row with
`INSERT INTO punch ... SELECT ... FROM punch_legacy WHERE id = ? FOR SHARE ON CONFLICT DO NOTHING`.

## Consequences

- A concurrent delete or correction either commits first (the copy sees the result, or
  nothing) or waits for the copy and then applies to both tables.
- `ON CONFLICT DO NOTHING` lets a dual-write that got there first win, since it is newer.
- The job is chunked and restartable: a stopped or failed run resumes from its last
  committed chunk (`BackfillJobIT`).
