#!/usr/bin/env bash
# Retry storm: the same confirm 5 times at once. Pass: five 201, one booking, one outbox row.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
load_branches; T=$(type_id 'Savings 30 min'); START=$(slot_start "$(next_weekday 4)" 11:00)
tok=$("$HERE/tokens.sh" customer 1 "retry-$RUN"); sub=$(jwt_sub "$tok")
out=$(oha -n 5 -c 5 --no-tui -m POST -H "Host: $API_HOST" -H "Authorization: Bearer $tok" \
  -H 'Content-Type: application/json' -d "$(confirm_body "${BRANCHES[1]}" "$T" "$START")" "$BASE/bookings" 2>&1)
st=$(printf '%s\n' "$out" | oha_status | tr '\n' ' '); echo "status: $st"
[ "$st" = "201 5 " ] || fail "expected five 201, got: $st"
nb=$(sql "select count(*) from booking b join customer c on c.id=b.customer_id where c.external_subject='$sub'")
[ "$nb" -eq 1 ] || fail "bookings for $sub: $nb"
no=$(sql "select count(*) from outbox o join booking b on b.id=o.booking_id join customer c on c.id=b.customer_id where c.external_subject='$sub'")
[ "$no" -eq 1 ] || fail "outbox rows for $sub: $no"
pass "retry: five 201, one booking, one outbox row"
