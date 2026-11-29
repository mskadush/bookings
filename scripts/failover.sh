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
MAIL_WAIT=${MAIL_WAIT:?}; mail0=$(mail_count)   # emails WireMock had before this run
"$HERE/tokens.sh" customer "$N" "fo-$RUN" > "$WORK/tok"
: > "$WORK/log"   # request start epoch|end epoch|sub|branch|start|status (500 split: 500u = database_unavailable)
TIMEOUT=10
# probe TOKEN BODY -> HTTP status; 000 is a timeout or transport error
probe() {
  local f="$WORK/body.$BASHPID" out   # $BASHPID inside $(...) would be the subshell's, so take it first
  out=$(curl -s -m "$TIMEOUT" -o "$f" -w '%{http_code}' -X POST -H "Host: $API_HOST" \
    -H "Authorization: Bearer $1" -H 'Content-Type: application/json' -d "$2" "$BASE/bookings" || true)
  [ "$out" != 500 ] || ! grep -q '"database_unavailable"' "$f" || out=500u
  rm -f "$f"; echo "${out:-000}"
}
i=0
( while read -r tok; do
    i=$((i+1)); b=${BRANCHES[i % 50]}; slot=$((i / 50)); m=$(printf '%02d' $((slot * 30 % 60))); h=$((10 + slot / 2))
    start=$(slot_start "$DAY" "$h:$m"); sub=$(jwt_sub "$tok")
    ( rs=$(date +%s.%N); s=$(probe "$tok" "$(confirm_body "$b" "$T" "$start")"); echo "$rs|$(date +%s.%N)|$sub|$b|$start|$s" >> "$WORK/log" ) &
    sleep 0.2
  done < "$WORK/tok"; wait ) &
load=$!
sleep 10; echo "killing api1"; kill1=$(date +%s.%N); $DC kill api1; kill1_ret=$(date +%s.%N)
echo "$kill1 kill issued api1; $kill1_ret kill returned" >> "$WORK/failover-times"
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
echo "killing Patroni node $leader"; kill_ts=$(date +%s.%N); $DC kill "$leader"; kill_ret=$(date +%s.%N)   # offsets are measured from kill_ts, the issue time
echo "$kill_ts kill issued $leader (${KILL_NODE:+override}${KILL_NODE:-role $KILL_ROLE}); $kill_ret kill returned" >> "$WORK/failover-times"
wait "$load"
"$HERE/failover-report.sh" "$WORK" "$kill1" "$kill_ts" "$TIMEOUT" > "$WORK/report" || report_rc=$?
cat "$WORK/report" >> "$WORK/failover-times"
for n in pg1 pg2; do $DC logs --no-color "$n" > "$WORK/patroni-$n.log" 2>&1 || true; done
grep -h "promoted" "$WORK"/patroni-pg*.log > "$WORK/promoted.log" || true
cat "$WORK/failover-times"; echo "promotions: $(wc -l < "$WORK/promoted.log") line(s) in $WORK/promoted.log"
$DC up -d api1 "$leader" >/dev/null   # bring them back (the old leader rejoins as standby)
for _ in $(seq 60); do sql "select 1" >/dev/null 2>&1 && break; sleep 2; done
ok=$(grep -c '|201$' "$WORK/log" || true)
echo "201s: $ok of $N; status mix: $(cut -d'|' -f6 "$WORK/log" | sort | uniq -c | tr '\n' ' ')"
# a 500 for a booking that did commit (a commit cut off at socketTimeout) is fine: only the 201s are checked below
vals=$(grep '|201$' "$WORK/log" | awk -F'|' '{printf "%s('"'"'%s'"'"','"'"'%s'"'"')", (NR>1?",":""), $3, $5}')
[ -n "$vals" ] || fail "no 201 seen"
missing=$(sql "select count(*) from (values $vals) v(sub,ts) where not exists
  (select 1 from booking b join customer c on c.id=b.customer_id
   where c.external_subject=v.sub and lower(b.period)=v.ts::timestamptz and b.status<>'CANCELLED')")
# every confirmed booking needs its email (at least once) within MAIL_WAIT s: the outbox workers must survive the failover
need=$((mail0 + ok))
for _ in $(seq "$MAIL_WAIT"); do [ "$(mail_count)" -ge "$need" ] && break; sleep 1; done
mails=$(( $(mail_count) - mail0 ))
[ "$mails" -ge "$ok" ] || echo "FAIL only $mails emails for $ok confirmed bookings after ${MAIL_WAIT}s"
# both checks run before the verdict, so a FAIL on the report still shows whether a booking was lost
[ "$missing" -eq 0 ] || echo "FAIL $missing confirmed bookings missing after failover"
[ "${report_rc:-0}" -eq 0 ] && report_ok=1 || { report_ok=0; grep '^FAIL' "$WORK/report"; }
[ "$missing" -eq 0 ] && [ "$report_ok" -eq 1 ] && [ "$mails" -ge "$ok" ] ||
  fail "failover: $missing bookings missing; $mails of $ok emails; report $([ "$report_ok" -eq 1 ] && echo ok || echo FAILED)"
pass "failover: all $ok confirmed bookings present with $mails emails; $(tail -1 "$WORK/report")"
