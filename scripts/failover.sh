#!/usr/bin/env bash
# Failover: confirm stream (~5/s, DUR s); kill an api container, then the Patroni leader.
# The Patroni node to kill: KILL_NODE=pg1|pg2 (override), else KILL_ROLE=leader|replica (default leader) looked up
# from Patroni's REST /primary on each node. Logs the kill time, the first 201 whose request STARTED after the kill,
# the time to the first 201 after the error/timeout gap, and the Patroni promotion lines into $WORK.
# Pass: every 201 seen is in the DB afterwards; no error before the first kill.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
DUR=${FAILOVER_DUR:?}; N=$((DUR*5)); DC="docker compose -f $ROOT/compose.yaml"
T=$(type_id 'Business 30 min'); DAY=$(next_weekday 5); load_branches
"$HERE/tokens.sh" customer "$N" "fo-$RUN" > "$WORK/tok"
: > "$WORK/log"   # request start epoch|end epoch|sub|branch|start|status
i=0
( while read -r tok; do
    i=$((i+1)); b=${BRANCHES[i % 50]}; slot=$((i / 50)); m=$(printf '%02d' $((slot * 30 % 60))); h=$((10 + slot / 2))
    start=$(slot_start "$DAY" "$h:$m"); sub=$(jwt_sub "$tok")
    ( rs=$(date +%s.%N); s=$(confirm_once "$tok" "$(confirm_body "$b" "$T" "$start")"); echo "$rs|$(date +%s.%N)|$sub|$b|$start|$s" >> "$WORK/log" ) &
    sleep 0.2
  done < "$WORK/tok"; wait ) &
load=$!
sleep 10; kill1=$(date +%s.%N); echo "killing api1"; $DC kill api1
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
kill_ts=$(date +%s.%N); echo "$kill_ts killed $leader (${KILL_NODE:+override}${KILL_NODE:-role $KILL_ROLE})" >> "$WORK/failover-times"
echo "killing Patroni node $leader"; $DC kill "$leader"
wait "$load"
# first 201 whose request started after the kill (in-flight writes and late answers do not count)
first=$(awk -F'|' -v k="$kill_ts" '$1>=k && $6=="201" {print $1; exit}' "$WORK/log")
# the error/timeout gap: the first failure that started after the kill; recovery is the first 201 started after it ended
gap=$(awk -F'|' -v k="$kill_ts" '$1>=k && $6!="201" && !f {f=1; print $2}' "$WORK/log")
rec=""; [ -z "$gap" ] || rec=$(awk -F'|' -v g="$gap" '$1>=g && $6=="201" {print $1; exit}' "$WORK/log")
echo "${first:-none} first 201 started after the kill (+$(awk -v a="${first:-0}" -v k="$kill_ts" 'BEGIN{printf "%.1f", a-k}') s)" >> "$WORK/failover-times"
if [ -z "$gap" ]; then echo "no failed request after the kill" >> "$WORK/failover-times"
else echo "${rec:-none} first 201 started after the gap (+$(awk -v a="${rec:-0}" -v k="$kill_ts" 'BEGIN{printf "%.1f", a-k}') s after the kill)" >> "$WORK/failover-times"; fi
for n in pg1 pg2; do $DC logs --no-color "$n" > "$WORK/patroni-$n.log" 2>&1 || true; done
grep -h "promoted" "$WORK"/patroni-pg*.log > "$WORK/promoted.log" || true
cat "$WORK/failover-times"; echo "promotions: $(wc -l < "$WORK/promoted.log") line(s) in $WORK/promoted.log"
$DC up -d api1 "$leader" >/dev/null   # bring them back (the old leader rejoins as standby)
for _ in $(seq 60); do sql "select 1" >/dev/null 2>&1 && break; sleep 2; done
ok=$(grep -c '|201$' "$WORK/log" || true)
early=$(awk -F'|' -v k="$kill1" '$1<k && $6!="201"' "$WORK/log" | wc -l)
echo "201s: $ok of $N; status mix: $(cut -d'|' -f6 "$WORK/log" | sort | uniq -c | tr '\n' ' ')"
[ "$early" -eq 0 ] || fail "$early errors before the first kill"
vals=$(grep '|201$' "$WORK/log" | awk -F'|' '{printf "%s('"'"'%s'"'"','"'"'%s'"'"')", (NR>1?",":""), $3, $5}')
[ -n "$vals" ] || fail "no 201 seen"
missing=$(sql "select count(*) from (values $vals) v(sub,ts) where not exists
  (select 1 from booking b join customer c on c.id=b.customer_id
   where c.external_subject=v.sub and lower(b.period)=v.ts::timestamptz and b.status<>'CANCELLED')")
[ "$missing" -eq 0 ] || fail "$missing confirmed bookings missing after failover"
pass "failover: all $ok confirmed bookings present"
