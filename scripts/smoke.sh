#!/usr/bin/env bash
# Stack healthy, one confirm 201, one email in WireMock, a trace in Tempo. Run after `docker compose up -d --build --wait`.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
bad=$(docker compose -f "$ROOT/compose.yaml" ps --format '{{.Service}} {{.Health}}' | grep -v ' healthy$' || true)
[ -z "$bad" ] || fail "not healthy: $bad"
"$HERE/reset.sh" >/dev/null
tok=$("$HERE/tokens.sh" customer 1 "smoke-$RUN"); sub=$(jwt_sub "$tok")
[ -n "$sub" ] && [ "$sub" != "client_credentials" ] || fail "token has no usable sub"
T=$(type_id 'Mortgage 30 min')
s=$(confirm_once "$tok" "$(confirm_body 1 "$T" "$(slot_start "$(next_weekday 2)" 10:00)")")
[ "$s" = 201 ] || fail "confirm returned $s"
for _ in $(seq 30); do [ "$(mail_count)" -ge 1 ] && break; sleep 1; done
[ "$(mail_count)" -eq 1 ] || fail "emails in WireMock: $(mail_count)"
for _ in $(seq 30); do
  n=$(curl -sf "http://127.0.0.1:3200/api/search?q=%7Bresource.service.name%3D%22booking-api%22%7D&limit=1" | grep -c traceID || true)
  [ "$n" -ge 1 ] && break; sleep 2
done
[ "${n:-0}" -ge 1 ] || fail "no booking-api trace in Tempo"
pass "smoke: healthy, 201, one email, trace in Tempo"
