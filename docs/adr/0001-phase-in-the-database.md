# 1. Keep the migration phase in the database

Status: accepted

## Context

Every node must agree on which tables to write and read. Options were a config property
rolled out with a restart, a feature-flag service, or a row in the database being migrated.

## Decision

The phase lives in `migration_state`, a single row per migration. Writers read it with
`SELECT ... FOR SHARE` inside their own transaction; a phase change takes `FOR UPDATE`.
Reads use a value cached for at most `zdm.phase-cache-ttl` (1 s).

## Consequences

- A phase change cannot commit while a write that saw the old phase is still open, so no
  write straddles a switch (`PhaseLockingIT`).
- No restart and no extra service. The flag is as available as the data it protects.
- Every write takes a shared row lock. That is cheap at this scale; at very high write
  rates a version number checked at commit would avoid the extra lock traffic.
- Phases move one step at a time, and neighbouring phases always share a written table,
  so a node reading a one-second-old phase is still correct (`MigrationPhaseTest`).
