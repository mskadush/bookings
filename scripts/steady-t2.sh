#!/usr/bin/env bash
# T2 steady: 1,000 picker views/s over 800 branches x 3 skills x 3 days, plus 50 confirms/s, through Traefik for DUR seconds.
# Run scripts/seed-t2.sh first. Pass: read p99 < 200 ms, no errors, all confirms 201, cache hit rate > 80%, pool wait p99 < 100 ms (each needs data).
# A warm-up pass reads every hot URL once first: the measured run is the steady state, not the cold start after a deploy.
# DUR defaults to 120. The warm-up fills the cache and the TTL is 5 min, so nothing expires during the run: the measured hit rate
# counts eviction misses only. The gate uses an estimate that subtracts the TTL misses (PODS x 7,200 keys / TTL s, per 1,000 views/s).
PODS=${PODS:-2}; TTL_S=${TTL_S:-300}
set -euo pipefail
. "$(dirname "$0")/lib.sh"
DUR=${DUR:-120}
PROM=${PROM:-http://127.0.0.1:9090}
[ "$(sql 'select count(*) from branch')" -ge 800 ] || fail "run scripts/seed-t2.sh first"
D1=$(next_weekday 1); D2=$(next_weekday 2); D3=$(next_weekday 3)
T=$(type_id 'Mortgage 30 min')
for t in 'Mortgage 30 min' 'Savings 30 min' 'Business 30 min'; do
  for d in "$D1" "$D2" "$D3"; do seq 1 800 | sed "s|.*|$BASE/branches/&/free?type=$(type_id "$t")\&day=$d|"; done
done > "$WORK/urls"
N=$((DUR*50))
"$HERE/tokens.sh" customer "$N" "steady2-$RUN" > "$WORK/tok"
[ "$(sort -u "$WORK/tok" | wc -l)" -eq "$N" ] || fail "tokens are not $N distinct customers"
rtok=$(head -1 "$WORK/tok")
oha -n "$(wc -l < "$WORK/urls")" -c 50 --no-tui -H "Host: $API_HOST" -H "Authorization: Bearer $rtok" \
  --urls-from-file "$WORK/urls" > /dev/null 2>&1 || true
START=$(date +%s)
oha -z "${DUR}s" -q 1000 -c 200 --no-tui -H "Host: $API_HOST" -H "Authorization: Bearer $rtok" \
  --urls-from-file "$WORK/urls" > "$WORK/reads.txt" 2>&1 &
: > "$WORK/conf"
i=0
while read -r tok; do
  i=$((i+1)); b=$((1 + i % 800)); slot=$((i / 800))
  m=$(printf '%02d' $((slot * 30 % 60))); h=$((10 + slot / 2))
  ( r=$(curl -s -w ' %{http_code}' -H "Host: $API_HOST" -H "Authorization: Bearer $tok" -H 'Content-Type: application/json' \
      -d "$(confirm_body "$b" "$T" "$(slot_start "$D2" "$h:$m")")" "$BASE/bookings")
    echo "${r##* } $(printf '%s' "${r% *}" | grep -o '"error":"[^"]*"' | cut -d'"' -f4)" >> "$WORK/conf" ) &
  sleep 0.02
done < "$WORK/tok"
wait
p99=$(grep -E '99\.00%' "$WORK/reads.txt" | grep -oE '[0-9.]+ (ms|sec)' | head -1)
echo "reads p99: $p99"; grep -A8 'Status code distribution' "$WORK/reads.txt" || true
bad=$(oha_status < "$WORK/reads.txt" | grep -v '^200 ' || true)
[ -z "$bad" ] || fail "read errors: $bad"
case "$p99" in
  *" ms") ms=${p99% ms};;
  *" sec") ms=$(awk "BEGIN{print ${p99% sec} * 1000}");;
  *) fail "no read p99 in the oha output";;
esac
awk "BEGIN{exit !($ms < 200)}" || fail "p99 $ms ms >= 200 ms"
echo "confirm results (status error):"; sort "$WORK/conf" | uniq -c
nok=$(grep -c '^201 ' "$WORK/conf" || true)
[ "$nok" -eq "$N" ] || fail "confirms: $nok of $N returned 201"
sleep 15 # the agent pushes metrics every 10 s
W=$(( $(date +%s) - START ))
prom() { curl -sfG "$PROM/api/v1/query" --data-urlencode "query=$1" | grep -o '"value":\[[^]]*\]' | sed -E 's/.*,"([^"]*)"\]/\1/'; }
rate=$(prom "sum(increase(booking_cache_requests_total{result=\"hit\"}[${W}s])) / sum(increase(booking_cache_requests_total[${W}s]))")
[ -n "$rate" ] || fail "no booking_cache_requests_total in Prometheus"
est=$(awk "BEGIN{print $rate - $PODS * 7200 / $TTL_S / 1000}")
echo "cache hit rate: measured $rate, steady-state estimate $est (TTL misses subtracted)"
awk "BEGIN{exit !($est > 0.8)}" || fail "cache hit rate estimate $est <= 0.8 (measured $rate)"
wait99=$(prom "histogram_quantile(0.99, sum by (le) (rate(booking_db_pool_wait_ms_bucket[${W}s])))")
[ -n "$wait99" ] && [ "$wait99" != NaN ] || fail "no booking_db_pool_wait_ms_bucket data in Prometheus"
echo "pool wait p99 (ms): $wait99"
awk "BEGIN{exit !($wait99 < 100)}" || fail "pool wait p99 ${wait99} ms >= 100 ms"
pass "steady-t2: p99 ${ms} ms, hit rate $rate (estimate $est), $nok/$N confirms 201, pool wait p99 ${wait99} ms"
