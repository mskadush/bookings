#!/usr/bin/env bash
# Closure race: closures and confirms on the same day of the first branch, concurrently.
# Pass: no live booking overlaps a closure (checked for up to 30 s, as displacement runs after the closure commit).
set -euo pipefail
. "$(dirname "$0")/lib.sh"
N=${N:-200}; T=$(type_id 'Savings 30 min'); DAY=$(next_weekday 6); load_branches; B1=${BRANCHES[0]}
stok=$("$HERE/tokens.sh" staff staff-1-1)
"$HERE/tokens.sh" customer "$N" "cr-$RUN" > "$WORK/tok"
i=0
( while read -r tok; do
    i=$((i+1)); slot=$((i % 16)); m=$(printf '%02d' $((slot % 2 * 30))); h=$((9 + slot / 2))
    ( confirm_once "$tok" "$(confirm_body "$B1" "$T" "$(slot_start "$DAY" "$h:$m")")" >/dev/null ) &
    sleep 0.05
  done < "$WORK/tok"; wait ) &
load=$!
for h in 10 12 14; do   # three two-hour... one-hour closures while confirms flow
  sleep 2
  curl -s -o /dev/null -w 'closure %{http_code}\n' -X POST "$BASE/staff/branches/$B1/closures" -H "Host: $API_HOST" \
    -H "Authorization: Bearer $stok" -H 'Content-Type: application/json' \
    -d "{\"from\":\"$(slot_start "$DAY" "$h:00")\",\"to\":\"$(slot_start "$DAY" "$((h+1)):00")\",\"reason\":\"race\"}"
done
wait "$load"
Q="select count(*) from booking b join closure c on c.branch_id=b.branch_id and c.period && b.period where b.status<>'CANCELLED'"
for _ in $(seq 30); do n=$(sql "$Q"); [ "$n" -eq 0 ] && break; sleep 1; done
[ "$n" -eq 0 ] || fail "$n live bookings inside a closure"
[ "$(sql "select count(*) from closure")" -eq 3 ] || fail "closures not created"
pass "closure race: no live booking inside a closure"
