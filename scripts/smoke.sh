#!/usr/bin/env bash
# Stack healthy, one confirm 201, one email in WireMock, a trace in Tempo. Run after `docker compose up -d --build --wait`.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
bad=$(docker compose -f "$ROOT/compose.yaml" ps --format '{{.Service}} {{.Health}}' | grep -E ' (unhealthy|starting)$' || true)
[ -z "$bad" ] || fail "not healthy: $bad"
"$HERE/reset.sh" >/dev/null
tok=$("$HERE/tokens.sh" customer 1 "smoke-$RUN"); sub=$(jwt_sub "$tok")
[ -n "$sub" ] && [ "$sub" != "client_credentials" ] || fail "token has no usable sub"
T=$(type_id 'Mortgage 30 min'); load_branches
s=$(confirm_once "$tok" "$(confirm_body "${BRANCHES[0]}" "$T" "$(slot_start "$(next_weekday 2)" 10:00)")")
[ "$s" = 201 ] || fail "confirm returned $s"
for _ in $(seq 30); do [ "$(mail_count)" -ge 1 ] && break; sleep 1; done
[ "$(mail_count)" -eq 1 ] || fail "emails in WireMock: $(mail_count)"
for _ in $(seq 30); do
  n=$(curl -sf "http://127.0.0.1:3200/api/search?q=%7Bresource.service.name%3D%22booking-api%22%7D&limit=1" | grep -c traceID || true)
  [ "$n" -ge 1 ] && break; sleep 2
done
[ "${n:-0}" -ge 1 ] || fail "no booking-api trace in Tempo"
cl=$(curl -sf http://127.0.0.1:8008/cluster || curl -sf http://127.0.0.1:8009/cluster) || fail "Patroni /cluster unreachable"
printf '%s' "$cl" | grep -q '"role": *"leader"' || fail "Patroni has no leader"
printf '%s' "$cl" | grep -q '"role": *"sync_standby"' || fail "Patroni has no sync standby"
for _ in $(seq 30); do
  n=$(curl -sfG "http://127.0.0.1:3100/loki/api/v1/query_range" --data-urlencode 'query={service_name=~"booking-.*"}' --data-urlencode 'limit=1' | grep -c '"values":\[\[' || true)
  [ "$n" -ge 1 ] && break; sleep 2
done
[ "${n:-0}" -ge 1 ] || fail "no booking log line in Loki"
pass "smoke: healthy, 201, one email, trace in Tempo, Patroni leader + sync standby, log in Loki"
