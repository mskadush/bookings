#!/usr/bin/env bash
# Adds branches 51..800 (and their advisors, shifts, staff) to the Tier 1 seed. Safe to run twice.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
psql "$PGCONN" -v ON_ERROR_STOP=1 -q -f "$ROOT/infra/seed/tier2.sql"
n=$(sql "select count(*) from branch")
[ "$n" -ge 800 ] || fail "branches: $n, expected 800"
gaps=$(sql "select count(*) from branch b, skill s where not exists (select 1 from advisor a join advisor_skill k on k.advisor_id = a.id
  where a.branch_id = b.id and k.skill_id = s.id)")
[ "$gaps" -eq 0 ] || fail "$gaps branch/skill pairs have no advisor with that skill (re-seed on a fresh database)"
echo "seeded: $n branches"
