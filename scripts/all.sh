#!/usr/bin/env bash
# Runs every scenario in order, resetting between them. Non-zero exit if any fails.
set -uo pipefail
D=$(cd "$(dirname "$0")" && pwd); rc=0
"$D/seed-t2.sh" || exit 1
for s in steady steady-t2 storm retry closure-race failover edge residency hot redis-failover; do
  echo "=== $s"; "$D/reset.sh" >/dev/null && REGION=de "$D/reset.sh" >/dev/null || { echo "reset failed"; exit 1; }
  "$D/$s.sh" || { echo "=== $s FAILED"; rc=1; }
done
[ $rc -eq 0 ] && echo "ALL PASSED" || echo "SOME FAILED"
exit $rc
