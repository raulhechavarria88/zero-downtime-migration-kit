# 2. Dual-write inside one local transaction

Status: accepted

## Context

During the move, every write has to land in both shapes. Across two databases that needs
an outbox or change data capture; inside one database it can be a single transaction.

## Decision

Both tables live in the same PostgreSQL database and `PunchService` writes both in one
transaction. Writes to the new table are upserts, because the row may not be backfilled yet.

## Consequences

- A write lands in both tables or in neither; there is no window where they disagree.
- The kit isolates the expand/contract mechanics instead of the transport. A cross-database
  move keeps the same phases, backfill and reconciliation, and swaps the dual-write for an
  outbox relay (see the roadmap).
