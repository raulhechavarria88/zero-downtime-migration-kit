# 6. Outbox mode for a target in another database

Status: accepted

## Context

Moving a table to another database (a new service's store, another engine version, another
region) rules out a single transaction across both. Writing both databases from the request
path risks the classic dual-write failure: one commit succeeds, the other does not.

## Decision

`zdm.target.mode=outbox` keeps every phase, gate and job, and changes only how changes reach
the target:

- While legacy is written, a target change is a row in `punch_outbox`, inserted in the same
  local transaction as the legacy write. Legacy and the outbox can never disagree.
- One relay at a time (a transaction-scoped advisory lock) applies changes in `seq` order.
  Two writes to the same punch are serialized by the legacy row lock, so their seqs follow
  commit order. Rows are deleted by explicit seq, never by "seq <= last", because a lower
  seq can still be in flight when a higher one is visible.
- Delivery is at least once. Upserts carry `source_seq` and only apply if newer; backfill
  inserts do nothing on conflict; deletes are idempotent. A replayed batch converges.
- The backfill writes BACKFILL changes into the same outbox, under the same row lock, so it
  is ordered with live writes instead of racing them.
- Reconciliation re-checks a mismatching bucket for one relay round trip, and longer while
  the outbox still holds a change for it. The first outbox demo run showed why the longer
  wait alone is not enough: a change can be applied, and leave the outbox, between the
  compare and the check.
- Repair compares fingerprints per bucket in memory and queues fixes through the outbox,
  skipping punches with a change still in flight.
- `NEW_ONLY` writes the target directly, so the outbox must be empty first. The switch holds
  the phase row `FOR UPDATE`, which stops new changes from being queued, and waits up to
  `zdm.outbox.drain-timeout` (2 s) for the relay. Writes pause for that long at most.

## Consequences

- Reads after cutover trail writes by the relay delay (at least one poll interval,
  100 ms by default, more when the relay falls behind). `outboxBacklog` on the phase endpoint and the
  `zdm_outbox_backlog` metric show it.
- The id sequence and phase table stay in the application database. Moving them is the
  last step of retiring it and is out of scope here.
