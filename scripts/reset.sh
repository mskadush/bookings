#!/usr/bin/env bash
# Clears bookings, outbox, audit, closures and customers; restores the seed advisor skills; clears WireMock's journal.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
sql "truncate audit, outbox, booking, customer, closure restart identity cascade"
sql "insert into advisor_skill select a.id, s.id from advisor a, skill s where (a.id + s.id) % 3 <> 0 on conflict do nothing"
curl -sf -X DELETE "$WM/__admin/requests" >/dev/null
echo "reset done"
