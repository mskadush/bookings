#!/usr/bin/env bash
# REGION (default uk). Edge and regional stack healthy, Redis with a replica and 3 sentinels, one confirm 201, one email in WireMock, a trace in Tempo. Run after scripts/up.sh.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
bad=$({ rc ps --format '{{.Service}} {{.Health}}'; docker compose -p booking-edge -f "$ROOT/compose.edge.yaml" ps --format '{{.Service}} {{.Health}}'; } | grep -E ' (unhealthy|starting)$' || true)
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
  n=$(curl -sf "http://127.0.0.1:$(rv TEMPO_PORT)/api/search?q=%7Bresource.service.name%3D%22booking-api%22%7D&limit=1" | grep -c traceID || true)
  [ "$n" -ge 1 ] && break; sleep 2
done
[ "${n:-0}" -ge 1 ] || fail "no booking-api trace in Tempo"
cl=$(curl -sf "http://127.0.0.1:$(rv PG1_API_PORT)/cluster" || curl -sf "http://127.0.0.1:$(rv PG2_API_PORT)/cluster" ||
  curl -sf "http://127.0.0.1:$(rv PG3_API_PORT)/cluster") || fail "Patroni /cluster unreachable"
roles() { printf '%s' "$cl" | grep -oE "\"role\": *\"$1\"" | wc -l; }
[ "$(roles leader)" -eq 1 ] || fail "Patroni: $(roles leader) leaders, expected 1"
[ "$(roles sync_standby)" -eq 1 ] || fail "Patroni: $(roles sync_standby) sync standbys, expected 1"
# Two standbys in all: the one sync standby plus one more (Patroni names it "replica").
[ "$(roles replica)" -eq 1 ] || fail "Patroni: $(roles replica) async replicas, expected 1 (2 standbys with the sync one)"
for _ in $(seq 30); do
  n=$(curl -sfG "http://127.0.0.1:$(rv LOKI_PORT)/loki/api/v1/query_range" --data-urlencode 'query={service_name=~"booking-.*"}' --data-urlencode 'limit=1' | grep -c '"values":\[\[' || true)
  [ "$n" -ge 1 ] && break; sleep 2
done
[ "${n:-0}" -ge 1 ] || fail "no booking log line in Loki, Redis + replica + 3 sentinels"
[ "$(rc exec -T redis-1 redis-cli info replication | grep -c 'connected_slaves:1')" -eq 1 ] || fail "redis-1 has no replica"
[ "$(rc exec -T sentinel-1 redis-cli -p 26379 sentinel master booking | grep -A1 '^num-other-sentinels' | tail -1)" = 2 ] || fail "sentinels do not see each other"
pass "smoke: healthy, 201, one email, trace in Tempo, Patroni 1 leader + 1 sync standby + 1 replica, log in Loki, Redis + replica + 3 sentinels"
