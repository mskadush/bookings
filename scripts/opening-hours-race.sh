#!/usr/bin/env bash
# Opening-hours race: span PUTs and confirms on the same day of the first branch, concurrently.
# Pass: no live booking lies outside every opening span (checked for up to 30 s, as displacement runs after the PUT commits).
set -euo pipefail
. "$(dirname "$0")/lib.sh"
N=${RACE_N:?}; T=$(type_id 'Savings 30 min'); DAY=$(next_weekday 6); load_branches; B1=${BRANCHES[0]}
stok=$("$HERE/tokens.sh" staff staff-1-1)
"$HERE/tokens.sh" customer "$N" "cr-$RUN" > "$WORK/tok"
i=0
( while read -r tok; do
    i=$((i+1)); slot=$((i % 16)); m=$(printf '%02d' $((slot % 2 * 30))); h=$((9 + slot / 2))
    ( confirm_once "$tok" "$(confirm_body "$B1" "$T" "$(slot_start "$DAY" "$h:$m")")" >/dev/null ) &
    sleep 0.05
  done < "$WORK/tok"; wait ) &
load=$!
sp() { printf '{"from":"%s","to":"%s"}' "$(slot_start "$DAY" "$1")" "$(slot_start "$DAY" "$2")"; }
# each PUT replaces the whole 09:00-17:00 window and opens one more half-hour gap
for body in "$(sp 09:00 10:00),$(sp 10:30 17:00)" \
            "$(sp 09:00 10:00),$(sp 10:30 12:00),$(sp 12:30 17:00)" \
            "$(sp 09:00 10:00),$(sp 10:30 12:00),$(sp 12:30 14:00),$(sp 14:30 17:00)"; do
  sleep 2
  curl -s -o /dev/null -w 'opening-hours %{http_code}\n' -X PUT "$BASE/staff/branches/$B1/opening-hours" -H "Host: $API_HOST" \
    -H "Authorization: Bearer $stok" -H 'Content-Type: application/json' -d "[$body]"
done
wait "$load"
Q="select count(*) from booking b where b.status<>'CANCELLED' and not exists (select 1 from opening_hours o where o.branch_id=b.branch_id and o.period @> b.period)"
for _ in $(seq 30); do n=$(sql "$Q"); [ "$n" -eq 0 ] && break; sleep 1; done
[ "$n" -eq 0 ] || fail "$n live bookings outside every opening span"
W="select count(*) from opening_hours where branch_id='$B1' and period && tstzrange('$(slot_start "$DAY" 09:00)','$(slot_start "$DAY" 17:00)')"
[ "$(sql "$W")" -eq 4 ] || fail "opening spans not replaced"
pass "opening-hours race: no live booking outside the opening spans"
