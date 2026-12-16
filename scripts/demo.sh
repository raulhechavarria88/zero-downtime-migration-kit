#!/usr/bin/env bash
# Walks the whole migration while k6 keeps traffic flowing. Assumes the app is running on :8080
# and the database was seeded (see README "Run the demo"). Needs curl, jq and k6
# (set K6_CMD to run k6 another way, e.g. from its Docker image).
set -euo pipefail
BASE=${BASE_URL:-http://localhost:8080}
step() { printf '\n== %s\n' "$*"; }
phase() { curl -fsS -X PUT "$BASE/admin/migration/phase/$1" && echo; }

# Starts a job, then polls it until it stops running. Prints the final job view.
run_job() {
  local id status
  id=$(curl -fsS -X POST "$BASE/admin/migration/$1" | jq -r .executionId)
  while :; do
    status=$(curl -fsS "$BASE/admin/migration/jobs/$id" | jq -r .status)
    case "$status" in STARTING|STARTED|STOPPING) sleep 2 ;; *) break ;; esac
  done
  curl -fsS "$BASE/admin/migration/jobs/$id"; echo
  [ "$status" = COMPLETED ] || { echo "$1 ended $status"; exit 1; }
}

# Outbox mode only: wait until the relay has caught up, so reconciliation compares settled data.
# Under live load the backlog never stays at zero, so "caught up" means a few batches at most.
wait_for_relay() {
  local backlog
  while backlog=$(curl -fsS "$BASE/admin/migration/phase" | jq -r .outboxBacklog); [ "$backlog" -gt "${MAX_BACKLOG:-500}" ]; do
    echo "  outbox backlog: $backlog"
    sleep 2
  done
}

step "Start load (k6, ${DURATION:-10m}) in the background"
${K6_CMD:-k6 run} --quiet --summary-export /tmp/zdm-k6-summary.json load/k6/punch-load.js > /tmp/zdm-k6.log 2>&1 &
K6=$!
sleep 15

step "EXPAND already applied by Flyway. Turn on dual-write"
phase DUAL_WRITE_READ_LEGACY

step "Backfill legacy rows into the new table"
run_job backfill

step "Wait for the outbox relay (no-op in same-database mode)"
wait_for_relay

step "Reconcile: counts and checksums per id bucket"
run_job reconcile

step "Cutover: read from the new table (refused if reconciliation is not clean)"
phase DUAL_WRITE_READ_NEW
sleep 30

step "Stop writing legacy (in outbox mode, retried until the outbox is empty)"
until phase NEW_ONLY 2>/dev/null; do sleep 1; done

step "Waiting for k6 to finish; it fails if a single request failed"
wait $K6 && echo "k6 passed: no failed requests" || { tail -40 /tmp/zdm-k6.log; exit 1; }

step "CONTRACT: restart the app with --spring.profiles.active=contract to drop punch_legacy"
