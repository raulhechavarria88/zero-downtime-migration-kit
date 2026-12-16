# Zero-Downtime Migration Kit

A working, testable demo of how to change a live database schema without a maintenance window.
A Spring Boot service keeps taking traffic from a load generator while its main table is moved
to a new shape using **expand/contract**, **dual-write**, a **Spring Batch backfill** and a
**reconciliation job** that has to prove both tables match before reads are cut over.

> Status: v0.1 scaffold. The full flow runs end to end in an integration test
> (`MigrationUnderLoadIT`). Items marked **(planned)** are not built yet.

## The scenario

A timekeeping service stores employee punches the way many older systems do:

| | `punch_legacy` (before) | `punch` (after) |
|---|---|---|
| Time | `punch_time TIMESTAMP` local wall-clock time + `site_tz` | `punched_at TIMESTAMPTZ`, an instant |
| Type | `CHAR(1)` `'I'` / `'O'` | `VARCHAR` `'IN'` / `'OUT'` |
| Id | `BIGSERIAL` | same id, from a shared sequence |

Local time without an offset is ambiguous for one hour every autumn and breaks payroll math
across time zones. The goal is to move every punch to the new table while the API keeps
accepting creates, corrections and deletes, with zero failed requests.

## How it works

```mermaid
flowchart LR
    k6[k6 load generator] -->|REST| api[Punch API]
    api --> svc[PunchService<br/>routes by phase]
    svc -->|write| legacy[(punch_legacy)]
    svc -->|write| target[(punch)]
    svc -.read.-> legacy
    svc -.read.-> target
    admin[Admin API] --> phase[(migration_state)]
    admin --> backfill[Backfill job<br/>Spring Batch]
    admin --> recon[Reconciliation job<br/>Spring Batch]
    backfill --> target
    recon --> legacy
    recon --> target
```

### Phases

Every node reads the current phase from `migration_state`. Each phase is compatible with its
neighbours, so nodes can switch one at a time (a unit test checks this property).

| Phase | Writes | Reads | What happens here |
|---|---|---|---|
| `LEGACY_ONLY` | legacy | legacy | Flyway `V2` has already **expanded** the schema; nothing uses it yet |
| `DUAL_WRITE_READ_LEGACY` | both | legacy | Backfill and reconciliation run |
| `DUAL_WRITE_READ_NEW` | both | new | **Cutover.** Rollback is one phase change, legacy is still current |
| `NEW_ONLY` | new | new | Legacy goes quiet; then the **contract** migration drops it |

### Safety mechanisms

These are the parts that usually go wrong in real migrations, and each one is in the code:

1. **Phase changes wait for in-flight writes.** Writers read the phase with `SELECT ... FOR SHARE`
   inside their transaction; a phase change takes `FOR UPDATE`. No write can straddle a switch.
2. **Dual-write is one transaction.** Both tables are in one database, so a write lands in both or
   neither. Writes to the new table are upserts, because the row may not be backfilled yet.
3. **Backfill never overwrites live data.** It inserts with `ON CONFLICT DO NOTHING`, since anything
   already in the target came from a newer dual-write.
4. **Backfill cannot resurrect deleted rows.** The reader pages only ids; the writer re-reads each row
   with `FOR SHARE` at write time. A concurrent delete either commits first (nothing is copied) or
   waits for the copy (and then deletes from both tables).
5. **Cutover is gated.** Moving to `DUAL_WRITE_READ_NEW` is refused unless the latest
   reconciliation run is clean. Phases can only move one step at a time.
6. **Contract is guarded.** `db/contract/V3__contract_drop_legacy.sql` only runs with the `contract`
   profile and raises an error unless the phase is `NEW_ONLY`.

### Reconciliation

The id space is split into buckets (10,000 ids by default). For each bucket the job compares
row counts and an `md5` over the rows normalized to the same text form
(`NormalizedSql.java` is the single definition, shared with the backfill). Results go to
`reconciliation_result`, so a mismatch points at a bucket small enough to diff by hand.

### The DST trap (on purpose)

`punch_time` cannot tell 01:30 EDT from 01:30 EST on the night clocks fall back. Java and
PostgreSQL may resolve that hour differently. The seed data avoids that hour today; a planned
scenario seeds it on purpose to show reconciliation catching a real conversion bug.

## Run it

Prerequisites: Java 21, Docker, [k6](https://k6.io).

```bash
docker compose up -d                          # PostgreSQL 17
./mvnw spring-boot:run                        # or: mvn spring-boot:run  (Flyway applies V1, V2)
docker compose exec -T postgres psql -U zdm -d zdm -v rows=1000000 < scripts/seed.sql
SEEDED_ROWS=1000000 ./scripts/demo.sh         # load + every phase; fails if any request failed
```

Tests (unit + Testcontainers integration test that migrates under concurrent writes):

```bash
mvn verify
```

### API

| Method | Path | |
|---|---|---|
| `POST` | `/punches` | create `{employeeCode, punchedAt, siteZone, type}` |
| `PUT` | `/punches/{id}` | correct a punch |
| `DELETE` | `/punches/{id}` | delete |
| `GET` | `/punches/{id}`, `/punches?employee=E1` | read |
| `GET` / `PUT` | `/admin/migration/phase[/{PHASE}]` | read or move the phase |
| `POST` | `/admin/migration/backfill` | run the backfill job |
| `POST` | `/admin/migration/reconcile` | run reconciliation, returns a summary |

Metrics: `/actuator/prometheus` (`zdm_punch_writes_total` by phase and operation).

## Project layout

```
src/main/java/io/github/raulbite/zdm/
  phase/    MigrationPhase, PhaseService (locking, cutover gate), AdminController
  punch/    PunchService (routes by phase), LegacyPunchStore, TargetPunchStore, REST API
  batch/    BackfillJobConfig, ReconciliationJobConfig, NormalizedSql, MigrationJobs
src/main/resources/db/
  migration/  V1 legacy schema, V2 expand (new table, shared sequence, migration_state)
  contract/   V3 contract (drop legacy), contract profile only
src/test/   MigrationPhaseTest, MigrationUnderLoadIT (Testcontainers)
load/k6/    punch-load.js: constant arrival rate, fails on any error or p95 > 250 ms
scripts/    seed.sql, demo.sh
```

## Roadmap

| Milestone | Scope | State |
|---|---|---|
| M1 | Phases, dual-write, backfill, reconciliation, cutover gate, integration test under load | done |
| M2 | Run `demo.sh` against 1M rows, record k6 results and a short GIF/asciinema for this README | planned |
| M3 | Grafana dashboard (writes per phase, backfill progress, reconciliation mismatches) in Compose | planned |
| M4 | DST-ambiguity scenario + a repair step that re-copies mismatched buckets | planned |
| M5 | Cross-database variant: dual-write via transactional outbox / CDC (Debezium) instead of one local transaction | planned |
| M6 | Rolling restart demo with two app instances behind a proxy, switching phases one node at a time | planned |

## Design notes and trade-offs

- **Why same-database dual-write?** It isolates the expand/contract mechanics. Real moves between
  databases need an outbox or CDC (M5), and the reconciliation job is what makes either trustworthy.
- **Phase cache.** Reads may use a phase up to `zdm.phase-cache-ttl` (1 s) old; writes always read it
  under lock. Neighbouring phases agree on reads, so a stale read is still correct.
- **`FOR SHARE` on every write** adds a shared lock on one row. Fine at demo scale; at very high write
  rates a version counter checked at commit would avoid the contention.

## License

MIT
