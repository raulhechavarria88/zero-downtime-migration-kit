# Zero-Downtime Migration Kit

A working, tested demo of changing a live database schema without a maintenance window.
A Spring Boot service keeps taking traffic while its main table moves to a new shape using
**expand/contract**, **dual-write**, a **Spring Batch backfill**, and a **reconciliation job**
that has to prove both copies match before reads are cut over. The new table can sit in the
same database or in **another database fed by a transactional outbox**.

Measured on one machine with 1,000,000 rows and k6 at 200 requests per second for the whole
migration, two app nodes behind nginx: **96,001 requests, 0 failed, p95 2.9 ms** in
same-database mode and **4.1 ms** in outbox mode. The details, and the bugs those runs found,
are in [docs/results.md](docs/results.md).

## The scenario

A timekeeping service stores employee punches the way many older systems do:

| | `punch_legacy` (before) | `punch` (after) |
|---|---|---|
| Time | `TIMESTAMP` local wall-clock time plus `site_tz` | `TIMESTAMPTZ`, an instant |
| Type | `CHAR(1)` `'I'` / `'O'` | `VARCHAR` `'IN'` / `'OUT'` |
| Id | `BIGSERIAL` | the same id, from a shared sequence |

Local time without an offset cannot say which of the two 01:30s happened on the night clocks
fall back, and it makes payroll math across zones error-prone. Every punch moves to the new
table while the API keeps accepting creates, corrections and deletes.

## How it works

```mermaid
flowchart LR
    k6[k6 load] --> lb[nginx]
    lb --> n1[node 1]
    lb --> n2[node 2]
    n1 & n2 -->|write| legacy[(punch_legacy)]
    n1 & n2 -->|"write (same DB)"| target[(punch)]
    n1 & n2 -->|"or queue (outbox mode)"| outbox[(punch_outbox)]
    outbox --> relay[relay] --> target2[(punch in target DB)]
    admin[admin API] --> phase[(migration_state)]
    admin --> jobs[backfill / reconcile / repair<br/>Spring Batch]
```

### Phases

Every node reads the current phase from `migration_state`. Neighbouring phases always share a
written table, so nodes can switch one at a time (`MigrationPhaseTest` checks this).

| Phase | Writes | Reads | What happens |
|---|---|---|---|
| `LEGACY_ONLY` | legacy | legacy | Flyway `V2` has already **expanded** the schema; nothing uses it yet |
| `DUAL_WRITE_READ_LEGACY` | both | legacy | Backfill, reconciliation and repair run here |
| `DUAL_WRITE_READ_NEW` | both | new | **Cutover.** Rolling back is one phase change, legacy is still current |
| `NEW_ONLY` | new | new | Legacy goes quiet; the **contract** migration may then drop it |

### Safety mechanisms

Each of these is a place where real migrations go wrong, and each has a test.

| Risk | What the kit does | Test |
|---|---|---|
| A write straddles a phase change | Writers read the phase `FOR SHARE` in their transaction; a change takes `FOR UPDATE` and waits for them | `PhaseLockingIT` |
| One table updated, the other not | Same-database: one local transaction. Outbox: legacy row and outbox row in one transaction | `MigrationUnderLoadIT`, `OutboxMigrationIT` |
| Backfill overwrites a newer live write | Insert with `ON CONFLICT DO NOTHING`: a row already there came from a newer dual-write | `BackfillJobIT` |
| Backfill resurrects a deleted punch | Reader pages ids only; the writer re-reads each row `FOR SHARE` at write time | `MigrationUnderLoadIT` |
| Cutover on unverified data | Refused unless the latest reconciliation run finished with no mismatch | `CutoverGateIT` |
| A long job holds an HTTP request, or dies halfway | Jobs run async, report progress, stop cooperatively and resume from the last chunk | `BackfillJobIT` |
| Two nodes run the same job | A Postgres advisory lock per job, released explicitly (pooled connections keep session locks) | `ClusterJobLockIT` |
| Dropping legacy too early | The contract migration only runs with the `contract` profile and raises unless the phase is `NEW_ONLY` | `ContractMigrationIT` |
| Daylight saving time | Legacy reads resolve the repeated hour like Postgres; reconciliation compares wall-clock time; a report lists ambiguous punches | `DstAmbiguityIT` |
| Outbox replays or lag | Ordered single relay, `source_seq`-guarded upserts, mismatches re-checked while changes are in flight, `NEW_ONLY` drains the outbox first | `OutboxMigrationIT`, `SettledComparisonTest` |

Why each decision was made is in the [architecture decision records](docs/adr).

### Reconciliation and repair

The id space is split into buckets (10,000 ids by default). For each bucket the job compares
row counts and an `md5` over the rows in one normalized text form. `NormalizedSql` is the only
definition of that form, shared by the backfill, reconciliation and repair. Results go to
`reconciliation_result`. A repair job re-copies only the rows that differ inside flagged
buckets, with legacy as the source of truth, and leaves exact instants the new table already
holds alone.

### The DST bug this project found

Testing the repeated autumn hour showed the code disagreed with itself: PostgreSQL reads
`2026-11-01 01:30 America/New_York` as standard time (06:30Z), while Java's `atZone` picks
daylight time (05:30Z). A punch read from legacy moved by an hour at cutover, and every
dual-written punch in that hour failed reconciliation. The fix and the policy are in
[ADR 5](docs/adr/0005-dst-ambiguous-local-times.md).

## Run it

Prerequisites: Java 21 and Docker. For the demo, also `jq` and k6 (or k6's Docker image).

```bash
./mvnw verify                                  # unit tests + Testcontainers integration tests
```

Single node against a local database:

```bash
docker compose up -d postgres
./mvnw spring-boot:run
```

The full demo, two nodes behind nginx on `:8080`, with Grafana on `:3000` and Prometheus on `:9090`:

```bash
docker compose --profile cluster --profile observability up -d --build
docker compose exec -T postgres psql -U zdm -d zdm -v rows=1000000 < scripts/seed.sql
SEEDED_ROWS=1000000 ./scripts/demo.sh          # load + every phase; fails if any request failed
```

Outbox mode (new table in a second database): add `-f docker-compose.yml -f docker-compose.outbox.yml`
to the `docker compose` commands. To finish, restart one node with `SPRING_PROFILES_ACTIVE=contract`
to drop `punch_legacy`.

### API

| Method | Path | |
|---|---|---|
| `POST` | `/punches` | create `{employeeCode, punchedAt, siteZone, type}` |
| `PUT` | `/punches/{id}` | correct a punch (404 if it does not exist) |
| `DELETE` | `/punches/{id}` | delete |
| `GET` | `/punches/{id}`, `/punches?employee=E1&limit=20` | read |
| `GET` | `/admin/migration/phase` | current phase and outbox backlog |
| `PUT` | `/admin/migration/phase/{PHASE}` | move one step (409 with the reason if refused) |
| `POST` | `/admin/migration/backfill` | start or resume the backfill (202, returns the execution) |
| `POST` | `/admin/migration/reconcile` | start a reconciliation run |
| `GET` | `/admin/migration/reconcile/{runId}` | run summary and mismatched buckets |
| `POST` | `/admin/migration/reconcile/{runId}/repair` | re-copy the buckets that run flagged |
| `GET` | `/admin/migration/jobs/{executionId}` | job status, read and write counts |
| `POST` | `/admin/migration/jobs/{executionId}/stop` | stop after the current chunk |
| `GET` | `/admin/migration/report/ambiguous-times` | legacy punches in a repeated autumn hour |

Errors are RFC 9457 problem details. Metrics are at `/actuator/prometheus`: `zdm_migration_phase`,
`zdm_punch_writes_total`, `zdm_backfill_rows_total`, `zdm_repair_rows_total`,
`zdm_outbox_backlog`, `zdm_outbox_relayed_total` and `zdm_reconcile_mismatched_buckets`, plus the
standard HTTP, JVM and connection pool metrics. The Grafana dashboard is provisioned automatically.

## Project layout

```
src/main/java/io/github/raulbite/zdm/
  phase/    MigrationPhase, PhaseService (locking, cutover gate, outbox drain), AdminController
  punch/    PunchService (routes by phase), legacy and target stores, TargetWriter, REST API
  batch/    backfill, reconciliation and repair jobs, NormalizedSql, cluster job lock, stop requests
  outbox/   outbox repository, relay, outbox-mode writer and repairer
  target/   where the new table lives: same database or a separate one
src/main/resources/db/
  migration/  V1 legacy, V2 expand, V3 reconciliation runs, V4 outbox
  contract/   V999 drop legacy (contract profile only)
  target/     the new table in a separate target database (outbox mode)
src/test/   unit tests and Testcontainers integration tests for both modes
load/k6/    constant-arrival-rate traffic; fails on any error or p95 over 250 ms
deploy/     nginx, Prometheus and Grafana configuration
docs/       architecture decision records and demo results
scripts/    seed data and the phase-by-phase demo
```

## Design notes

- **Phase cache.** Reads may use a phase up to 1 s old; writes always read it under lock.
  Neighbouring phases agree on reads, so a stale read is still correct.
- **`FOR SHARE` on every write** costs one shared row lock. At much higher write rates a
  version number checked at commit would avoid the extra lock traffic.
- **Outbox reads trail writes** after cutover by the relay delay, 100 ms by default.
- **Possible next steps:** move the id sequence and phase table to the target database to
  retire the old one completely, and run the cluster on Kubernetes with a rolling restart
  between phases.

## License

MIT
