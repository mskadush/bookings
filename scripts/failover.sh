#!/usr/bin/env bash
# Failover: confirm stream (~5/s, DUR s); kill an api container, then the Patroni leader.
# KILL_NODE=pg1|pg2 kills that node instead of the current leader, and logs kill time, first 201 after it and
# the Patroni promotion lines into $WORK. Pass: every 201 seen is in the DB afterwards; no error before the first kill.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
DUR=${DUR:-60}; N=$((DUR*5)); DC="docker compose -f $ROOT/compose.yaml"
T=$(type_id 'Business 30 min'); DAY=$(next_weekday 5); load_branches
"$HERE/tokens.sh" customer "$N" "fo-$RUN" > "$WORK/tok"
: > "$WORK/log"   # epoch|sub|branch|start|status
i=0; t0=$(date +%s)
( while read -r tok; do
    i=$((i+1)); b=${BRANCHES[i % 50]}; slot=$((i / 50)); m=$(printf '%02d' $((slot * 30 % 60))); h=$((10 + slot / 2))
    start=$(slot_start "$DAY" "$h:$m"); sub=$(jwt_sub "$tok")
    ( s=$(confirm_once "$tok" "$(confirm_body "$b" "$T" "$start")"); echo "$(date +%s)|$sub|$b|$start|$s" >> "$WORK/log" ) &
    sleep 0.2
  done < "$WORK/tok"; wait ) &
load=$!
sleep 10; kill1=$(date +%s); echo "killing api1"; $DC kill api1
sleep 15
leader=${KILL_NODE:-}
if [ -z "$leader" ]; then
  leader=pg1; [ "$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8008/primary)" = 200 ] || leader=pg2
fi
kill_ts=$(date +%s.%N); echo "$kill_ts killed $leader" >> "$WORK/failover-times"
echo "killing Patroni node $leader"; $DC kill "$leader"
wait "$load"
first=$(awk -F'|' -v k="${kill_ts%.*}" '$1>=k && $5=="201" {print $1; exit}' "$WORK/log")
echo "${first:-none} first 201 after the kill (epoch seconds; log resolution is 1 s)" >> "$WORK/failover-times"
for n in pg1 pg2; do $DC logs --no-color "$n" > "$WORK/patroni-$n.log" 2>&1 || true; done
grep -h "promoted" "$WORK"/patroni-pg*.log > "$WORK/promoted.log" || true
cat "$WORK/failover-times"; echo "promotions: $(wc -l < "$WORK/promoted.log") line(s) in $WORK/promoted.log"
$DC up -d api1 "$leader" >/dev/null   # bring them back (the old leader rejoins as standby)
for _ in $(seq 60); do sql "select 1" >/dev/null 2>&1 && break; sleep 2; done
ok=$(grep -c '|201$' "$WORK/log" || true)
early=$(awk -F'|' -v k="$kill1" '$1<k && $5!="201"' "$WORK/log" | wc -l)
echo "201s: $ok of $N; status mix: $(cut -d'|' -f5 "$WORK/log" | sort | uniq -c | tr '\n' ' ')"
[ "$early" -eq 0 ] || fail "$early errors before the first kill"
vals=$(grep '|201$' "$WORK/log" | awk -F'|' '{printf "%s('"'"'%s'"'"','"'"'%s'"'"')", (NR>1?",":""), $2, $4}')
[ -n "$vals" ] || fail "no 201 seen"
missing=$(sql "select count(*) from (values $vals) v(sub,ts) where not exists
  (select 1 from booking b join customer c on c.id=b.customer_id
   where c.external_subject=v.sub and lower(b.period)=v.ts::timestamptz and b.status<>'CANCELLED')")
[ "$missing" -eq 0 ] || fail "$missing confirmed bookings missing after failover"
pass "failover: all $ok confirmed bookings present"
