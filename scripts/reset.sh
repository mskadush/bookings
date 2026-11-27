#!/usr/bin/env bash
# Clears bookings, outbox, audit, closures, waiting-room windows and customers of REGION (default uk); restores the seed advisor skills; clears WireMock's journal.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
sql "truncate audit, outbox, booking, customer, closure, waiting_room_window restart identity cascade"
sql "insert into advisor_skill select a.id, s.id from advisor a, skill s where (a.id + s.id) % 3 <> 0 on conflict do nothing"
sql "update branch set waiting_room_mode = 'OFF'"
rc exec -T redis-1 redis-cli flushall >/dev/null
curl -sf -X DELETE "$WM/__admin/requests" >/dev/null
echo "reset done"
