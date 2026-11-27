#!/usr/bin/env bash
# Redis failover: freeze the Redis primary (docker pause: it stops answering, its name still resolves, as with a hung
# node; a stopped container loses its DNS name and sentinels then sit in TILT instead of failing over).
# Sentinel promotes the replica within seconds, the picker keeps answering
# 200 the whole time (Redis down is a cache miss), and after the switch the API publishes on the new primary.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
T=$(type_id 'Mortgage 30 min'); DAY=$(next_weekday 3)
"$HERE/tokens.sh" customer 2 "rf-$RUN" > "$WORK/tok"; tok1=$(sed -n 1p "$WORK/tok"); tok2=$(sed -n 2p "$WORK/tok")
master() { rc exec -T sentinel-1 redis-cli -p 26379 sentinel get-master-addr-by-name booking | head -1; }
[ "$(master)" = redis-1 ] || fail "expected redis-1 as primary at the start, got $(master)"
bad=0
( while true; do s=$(curl -s -o /dev/null -w '%{http_code}' -H "Host: $API_HOST" -H "Authorization: Bearer $tok1" \
      "$BASE/branches/1/free?type=$T&day=$DAY"); [ "$s" = 200 ] || echo "$s" >> "$WORK/bad"; sleep 0.2; done ) &
probe=$!
trap 'kill $probe 2>/dev/null || true' EXIT
rc pause redis-1
for _ in $(seq 40); do [ "$(master)" = redis-2 ] && break; sleep 1; done
[ "$(master)" = redis-2 ] || fail "sentinel did not promote redis-2"
sleep 3; kill "$probe" 2>/dev/null || true
[ ! -s "$WORK/bad" ] || fail "picker answered non-200 during the failover: $(sort "$WORK/bad" | uniq -c | tr '\n' ' ')"
# The API follows the new primary: a confirm publishes on branch:1 there.
rc exec -T redis-2 timeout 12 redis-cli psubscribe 'branch:*' > "$WORK/sub" 2>&1 &
sub=$!; sleep 2
[ "$(confirm_once "$tok2" "$(confirm_body 1 "$T" "$(slot_start "$DAY" 10:00)")")" = 201 ] || fail "confirm after failover"
wait "$sub" || true
grep -q CONFIRMED "$WORK/sub" || fail "no CONFIRMED event on the new primary"
rc unpause redis-1 >/dev/null
for _ in $(seq 30); do rc exec -T redis-1 redis-cli role | head -1 | grep -q slave && break; sleep 1; done
rc exec -T redis-1 redis-cli role | head -1 | grep -q slave || fail "redis-1 did not rejoin as a replica"
pass "redis-failover: redis-2 promoted, picker 200 throughout, publish follows the new primary, redis-1 rejoined as replica"
