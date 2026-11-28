#!/usr/bin/env bash
# Failover: confirm stream (~5/s, DUR s); kill an api container, then the Patroni leader.
# The Patroni node to kill: KILL_NODE=pg1|pg2 (override), else KILL_ROLE=leader|replica (default leader) looked up
# from Patroni's REST /primary on each node. Logs the kill time, the first 201 whose request STARTED after the kill,
# the time to the first 201 after the error/timeout gap, and the Patroni promotion lines into $WORK.
# Each request has a 10 s client timeout. Pass: every 201 seen is in the DB afterwards; no request hits the timeout;
# every non-201 is the api1 kill's 502/504, the one in-flight 500, or a 500 database_unavailable during the failover.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
DUR=${FAILOVER_DUR:?}; N=$((DUR*5)); DC="docker compose -f $ROOT/compose.yaml"
T=$(type_id 'Business 30 min'); DAY=$(next_weekday 5); load_branches
"$HERE/tokens.sh" customer "$N" "fo-$RUN" > "$WORK/tok"
: > "$WORK/log"   # request start epoch|end epoch|sub|branch|start|status (500 split: 500u = database_unavailable)
TIMEOUT=10
# probe TOKEN BODY -> HTTP status; 000 is a timeout or transport error
probe() {
  local out; out=$(curl -s -m "$TIMEOUT" -o "$WORK/body.$BASHPID" -w '%{http_code}' -X POST -H "Host: $API_HOST" \
    -H "Authorization: Bearer $1" -H 'Content-Type: application/json' -d "$2" "$BASE/bookings" || true)
  [ "$out" != 500 ] || ! grep -q '"database_unavailable"' "$WORK/body.$BASHPID" || out=500u
  rm -f "$WORK/body.$BASHPID"; echo "${out:-000}"
}
i=0
( while read -r tok; do
    i=$((i+1)); b=${BRANCHES[i % 50]}; slot=$((i / 50)); m=$(printf '%02d' $((slot * 30 % 60))); h=$((10 + slot / 2))
    start=$(slot_start "$DAY" "$h:$m"); sub=$(jwt_sub "$tok")
    ( rs=$(date +%s.%N); s=$(probe "$tok" "$(confirm_body "$b" "$T" "$start")"); echo "$rs|$(date +%s.%N)|$sub|$b|$start|$s" >> "$WORK/log" ) &
    sleep 0.2
  done < "$WORK/tok"; wait ) &
load=$!
sleep 10; echo "killing api1"; $DC kill api1; kill1=$(date +%s.%N)
sleep 15
KILL_ROLE=${KILL_ROLE:?set KILL_ROLE=leader|replica}
leader=${KILL_NODE:-}
if [ -z "$leader" ]; then
  is_primary() { [ "$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$1/primary")" = 200 ]; }   # pg1 :8008, pg2 :8009
  if is_primary 8008; then prim=pg1; elif is_primary 8009; then prim=pg2; else fail "no Patroni node reports itself primary"; fi
  case "$KILL_ROLE" in
    leader) leader=$prim;;
    replica) [ "$prim" = pg1 ] && leader=pg2 || leader=pg1;;
    *) fail "KILL_ROLE must be leader or replica";;
  esac
fi
echo "killing Patroni node $leader"; $DC kill "$leader"; kill_ts=$(date +%s.%N)
echo "$kill_ts killed $leader (${KILL_NODE:+override}${KILL_NODE:-role $KILL_ROLE})" >> "$WORK/failover-times"
wait "$load"
# reported from END times: when an answer came back, not when its request was sent
sort -t'|' -k2,2n "$WORK/log" > "$WORK/by-end"
first=$(awk -F'|' -v k="$kill_ts" '$2>=k && $6=="201" {print $2; exit}' "$WORK/by-end")
longest=$(awk -F'|' '{d=$2-$1; if (d>m) m=d} END{printf "%.1f", m}' "$WORK/log")
unavail=$(grep -c '|500u$' "$WORK/log" || true)
other5=$(awk -F'|' '$6 ~ /^5/ && $6 != "500u"' "$WORK/log" | wc -l)
timeouts=$(grep -c '|000$' "$WORK/log" || true)
echo "$(awk -v a="${first:-0}" -v k="$kill_ts" 'BEGIN{printf "%.1f", a-k}') s from the kill to the first 201 completing after it" >> "$WORK/failover-times"
echo "longest request $longest s; database_unavailable 500s: $unavail; other 5xx: $other5; timeouts: $timeouts" >> "$WORK/failover-times"
for n in pg1 pg2; do $DC logs --no-color "$n" > "$WORK/patroni-$n.log" 2>&1 || true; done
grep -h "promoted" "$WORK"/patroni-pg*.log > "$WORK/promoted.log" || true
cat "$WORK/failover-times"; echo "promotions: $(wc -l < "$WORK/promoted.log") line(s) in $WORK/promoted.log"
$DC up -d api1 "$leader" >/dev/null   # bring them back (the old leader rejoins as standby)
for _ in $(seq 60); do sql "select 1" >/dev/null 2>&1 && break; sleep 2; done
ok=$(grep -c '|201$' "$WORK/log" || true)
echo "201s: $ok of $N; status mix: $(cut -d'|' -f6 "$WORK/log" | sort | uniq -c | tr '\n' ' ')"
# allowed non-201: 502/504 from the api1 kill (between the two kills), the one in-flight 500 (spanning the kill),
# and 500 database_unavailable after the Patroni kill started
bad=$(awk -F'|' -v k1="$kill1" -v k="$kill_ts" '$6!="201" && !(
  (($6=="502"||$6=="504") && $1>=k1-1 && $1<k) || ($6=="500" && $1<k && $2>=k-1) || ($6=="500u" && $2>=k-1))' "$WORK/log")
[ -z "$bad" ] || fail "unexpected non-201 answers: $(echo "$bad" | cut -d'|' -f1,6 | tr '\n' ' ')"
[ "$timeouts" -eq 0 ] || fail "$timeouts requests hit the ${TIMEOUT}s client timeout"
awk -v l="$longest" -v t="$TIMEOUT" 'BEGIN{exit !(l <= t)}' || fail "a request lasted $longest s, past the ${TIMEOUT}s timeout"
vals=$(grep '|201$' "$WORK/log" | awk -F'|' '{printf "%s('"'"'%s'"'"','"'"'%s'"'"')", (NR>1?",":""), $3, $5}')
[ -n "$vals" ] || fail "no 201 seen"
missing=$(sql "select count(*) from (values $vals) v(sub,ts) where not exists
  (select 1 from booking b join customer c on c.id=b.customer_id
   where c.external_subject=v.sub and lower(b.period)=v.ts::timestamptz and b.status<>'CANCELLED')")
[ "$missing" -eq 0 ] || fail "$missing confirmed bookings missing after failover"
pass "failover: all $ok confirmed bookings present, longest request $longest s, $unavail database_unavailable"
