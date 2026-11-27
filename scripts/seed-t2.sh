#!/usr/bin/env bash
# Adds branches 51..800 (and their advisors, shifts, staff) to the Tier 1 seed. Safe to run twice.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
psql "$PGCONN" -v ON_ERROR_STOP=1 -q -f "$ROOT/infra/seed/tier2.sql"
n=$(sql "select count(*) from branch")
[ "$n" -ge 800 ] || fail "branches: $n, expected 800"
echo "seeded: $n branches"
