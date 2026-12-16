# Demo runs: 1 million punches under load

A full run of `scripts/demo.sh` against the Compose cluster: two app nodes behind nginx,
PostgreSQL 17, and k6 at a constant 200 requests per second for the whole migration.

## Setup

| | |
|---|---|
| Date | 2026-12-16 |
| Host | 4 vCPU, 15 GB RAM Linux container, everything on one machine |
| Data | 1,000,000 legacy punches from `scripts/seed.sql`, 5,000 employees, 4 time zones |
| Load | k6 `constant-arrival-rate`, 200 req/s for 8 minutes: 50% create, 35% list, 12% correct, 3% delete |
| Nodes | 2 Spring Boot nodes, Hikari pool of 20 each, phase cache TTL 1 s |

```bash
docker compose --profile cluster --profile observability up -d --build
docker compose exec -T postgres psql -U zdm -d zdm -v rows=1000000 < scripts/seed.sql
K6_CMD="docker run --rm -i --network zero-downtime-migration-kit_default \
  -e BASE_URL=http://proxy:8080 -e SEEDED_ROWS=1000000 -e DURATION=8m \
  -v $PWD/load:/home/k6/load:ro -v /tmp:/tmp grafana/k6 run" ./scripts/demo.sh
```

## What happened

| Step | Result |
|---|---|
| Dual-write on | phase `DUAL_WRITE_READ_LEGACY` on both nodes within the 1 s cache window |
| Backfill | 1,003,874 rows copied in 25.8 s (about 39,000 rows/s), while traffic kept writing |
| Reconcile | 101 buckets of 10,000 ids checked in 2.0 s, 0 mismatched |
| Cutover | `DUAL_WRITE_READ_NEW` accepted by the gate, then `NEW_ONLY` 30 s later |
| Contract | one node restarted with the `contract` profile; Flyway applied `V999`, `punch_legacy` dropped, the other node kept serving and restarted cleanly afterwards |

## Load generator

| Metric | Value |
|---|---|
| Requests | 96,001 at 200.0 req/s, none dropped |
| Failed requests | **0** |
| Checks passed | 96,001 of 96,001 |
| Latency p50 / p90 / p95 | 1.6 ms / 2.4 ms / 2.9 ms |
| Latency max | 197 ms |

Prometheus shows the slowest requests (up to about 190 ms) in the first minute of load,
which covers both JVM warm-up and the 26-second backfill, when each chunk holds share locks
on 1,000 legacy rows and a correction to one of them waits for that chunk to commit
(ADR 3). From cutover to the end of the run the slowest request per scrape stayed at or
under about 50 ms.

## Outbox mode

The same run with `docker-compose.outbox.yml`: the new table in a second PostgreSQL
instance, fed by the outbox relay (ADR 6).

| Step | Result |
|---|---|
| Backfill | 1,004,191 rows queued as BACKFILL changes in 28.5 s, under the same row locks |
| Relay | about 1.02 million changes applied over the run, peaking at about 28,400 changes/s (30 s rate) |
| Reconcile | started once the backlog was under 500; 101 buckets in 3.4 s, 0 mismatched |
| Cutover | `DUAL_WRITE_READ_NEW` accepted by the gate |
| New-only | switched under load: the switch held the phase lock while the relay drained the last changes |

| Metric | Value |
|---|---|
| Requests | 96,001 at 200.0 req/s |
| Failed requests | **0** |
| Latency p50 / p90 / p95 | 1.8 ms / 3.0 ms / 4.1 ms |
| Latency max | 320 ms, in the first minute (warm-up and backfill); at most about 40 ms after that |

The first two attempts at this run failed, and both failures led to fixes:

1. Cutover was refused: two buckets mismatched. A change had been applied, and left the
   outbox, between the bucket compare and the "anything in flight?" check, so the bucket was
   not re-checked. Reconciliation now always re-checks a mismatch for one relay round trip
   (`SettledComparison`).
2. `NEW_ONLY` was refused on every retry: under 200 req/s the outbox is never empty at a
   given instant. The switch now holds the phase row and waits for the relay to drain, which
   pauses writes for at most `zdm.outbox.drain-timeout`. The demo script also ignored the
   refusal, because its helper returned the status of `echo`, not `curl`.

## Caveats

- One machine runs the database, both nodes, nginx, Prometheus, Grafana and k6, so the
  numbers show behaviour under contention, not capacity.
- The seed data has no punches in the repeated autumn hour; `DstAmbiguityIT` covers that case.
