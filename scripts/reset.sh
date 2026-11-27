#!/usr/bin/env bash
# Clears bookings, outbox, audit, closures and customers; restores the seed advisor skills; clears WireMock's journal.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
sql "truncate audit, outbox, booking, customer, closure cascade"
sql "insert into advisor_skill select a.id, s.id from advisor a, skill s where (right(a.staff_subject, 1)::int + array_position(array['Mortgage', 'Savings', 'Business'], s.name)) % 3 <> 0 on conflict do nothing"
curl -sf -X DELETE "$WM/__admin/requests" >/dev/null
echo "reset done"
