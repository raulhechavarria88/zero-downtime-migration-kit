#!/usr/bin/env bash
# Walks the whole migration while k6 keeps traffic flowing. Assumes the app is running on :8080
# and the database was seeded (see README "Run the demo").
set -euo pipefail
BASE=${BASE_URL:-http://localhost:8080}
step() { printf '\n== %s\n' "$*"; }
phase() { curl -fsS -X PUT "$BASE/admin/migration/phase/$1"; echo; }

step "Start load (k6, 10 minutes) in the background"
k6 run --quiet load/k6/punch-load.js > /tmp/zdm-k6.log 2>&1 &
K6=$!
sleep 15

step "EXPAND already applied by Flyway (V2). Turn on dual-write"
phase DUAL_WRITE_READ_LEGACY

step "Backfill legacy rows into the new table"
curl -fsS -X POST "$BASE/admin/migration/backfill"; echo

step "Reconcile: counts and checksums per id bucket"
curl -fsS -X POST "$BASE/admin/migration/reconcile"; echo

step "Cutover: read from the new table (refused if reconciliation is not clean)"
phase DUAL_WRITE_READ_NEW
sleep 30

step "Stop writing legacy"
phase NEW_ONLY

step "Waiting for k6 to finish; it fails if a single request failed"
wait $K6 && echo "k6 passed: no failed requests" || { tail -40 /tmp/zdm-k6.log; exit 1; }

step "CONTRACT: restart the app with --spring.profiles.active=contract to drop punch_legacy"
