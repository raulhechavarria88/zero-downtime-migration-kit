# 5. Ambiguous local times resolve to standard time

Status: accepted

## Context

`punch_legacy` stores local wall-clock time plus a zone. When clocks fall back, an hour
repeats: `2026-11-01 01:30 America/New_York` is both 05:30Z and 06:30Z. Testing showed
the code disagreed with itself:

- PostgreSQL's `AT TIME ZONE` (used by the backfill) reads the repeated hour as standard
  time, the later instant.
- Java's `LocalDateTime.atZone` (used for legacy reads) picks the earlier instant.

So a punch read from legacy before cutover moved by an hour after cutover. Reconciliation
also flagged every dual-written punch in that hour, because the new table held the exact
instant and legacy could only say "01:30".

## Decision

- Legacy reads resolve the overlap like PostgreSQL (`withLaterOffsetAtOverlap`), so a punch
  reads the same on both sides of cutover.
- Reconciliation compares local wall-clock time at the site, the most legacy can express.
- `GET /admin/migration/report/ambiguous-times` lists legacy punches in a repeated hour,
  because nothing records which instant was meant and a person has to review them.

## Consequences

- Dual-written punches keep their exact instant in the new table: cutover fixes them.
- Backfilled punches in the repeated hour are resolved by policy, and the report makes
  that visible instead of silent.
- The ambiguity check assumes one-hour shifts. Zones with 30-minute shifts would need the
  interval changed.
