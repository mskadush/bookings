#!/usr/bin/env bash
# Failover: confirm stream (~5/s, DUR s); kill an api container, then the Patroni leader.
# Pass: every 201 seen is in the DB afterwards; no error before the first kill.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
DUR=${DUR:-60}; N=$((DUR*5)); DC="rc"
T=$(type_id 'Business 30 min'); DAY=$(next_weekday 5)
"$HERE/tokens.sh" customer "$N" "fo-$RUN" > "$WORK/tok"
: > "$WORK/log"   # epoch|sub|branch|start|status
i=0; t0=$(date +%s)
( while read -r tok; do
    i=$((i+1)); b=$((1 + i % 50)); slot=$((i / 50)); m=$(printf '%02d' $((slot * 30 % 60))); h=$((10 + slot / 2))
    start=$(slot_start "$DAY" "$h:$m"); sub=$(jwt_sub "$tok")
    ( s=$(confirm_once "$tok" "$(confirm_body "$b" "$T" "$start")"); echo "$(date +%s)|$sub|$b|$start|$s" >> "$WORK/log" ) &
    sleep 0.2
  done < "$WORK/tok"; wait ) &
load=$!
sleep 10; kill1=$(date +%s); echo "killing api1"; $DC kill api1
sleep 15
leader=
for n in 1 2 3; do
  [ "$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$(rv PG${n}_API_PORT)/primary")" = 200 ] && leader=pg$n
done
[ -n "$leader" ] || fail "no Patroni leader found"
echo "killing Patroni leader $leader"; $DC kill "$leader"
wait "$load"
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
# The outbox must recover on its own: a confirm after the failover sends its mail.
mails() { curl -sf "$WM/__admin/requests" | grep -o '"url" *: *"[^"]*"' | wc -l; }
before=$(mails)
tok=$("$HERE/tokens.sh" customer 1 "fo-mail-$RUN")
[ "$(confirm_once "$tok" "$(confirm_body 1 "$T" "$(slot_start "$(next_weekday 7)" 12:00)")")" = 201 ] || fail "confirm after failover"
for _ in $(seq 60); do [ "$(mails)" -gt "$before" ] && break; sleep 1; done
[ "$(mails)" -gt "$before" ] || fail "no mail within 60 s of a confirm after the failover: the outbox did not recover"
pass "failover: all $ok confirmed bookings present, and a confirm after it still sends its mail"
