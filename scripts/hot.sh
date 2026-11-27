#!/usr/bin/env bash
# Hot branch: thousands of attempts for 2 advisors. The waiting room must engage, the 409 rate must fall, the
# admitted holds must never exceed the free times, and expired holds must be swept. REGION (default uk).
set -euo pipefail
. "$(dirname "$0")/lib.sh"
N=${N:-1000}; BR=1
T=$(type_id 'Mortgage 30 min'); DAY=$(next_weekday 3); SKILL=$(sql "select skill_id from appointment_type where id=$T")
# Exactly two advisors with the skill, and one hour open (10:00-11:00Z): four free 30-minute times.
sql "delete from advisor_skill where skill_id=$SKILL and advisor_id in
       (select id from advisor where branch_id=$BR and id not in
         (select a.id from advisor a join advisor_skill s on s.advisor_id=a.id
          where a.branch_id=$BR and s.skill_id=$SKILL order by a.id limit 2))"
sql "insert into closure (branch_id, period, reason) values
       ($BR, tstzrange('$DAY 00:00Z', '$DAY 10:00Z', '[)'), 'hot'), ($BR, tstzrange('$DAY 11:00Z', '$DAY 23:59Z', '[)'), 'hot')"
sql "update branch set waiting_room_mode = 'AUTO' where id = $BR"
SLOTS=4
"$HERE/tokens.sh" customer "$N" "hot-$RUN" > "$WORK/tok"
BODY=$(confirm_body "$BR" "$T" "$(slot_start "$DAY" 10:00)")
export BASE API_HOST BODY WORK; export -f confirm_once oha_status
storm() { # TOKENFILE -> "201 409 429 other" counts
  rm -f "$WORK"/s*; local i=0
  while read -r t; do i=$((i+1)); echo "$i $t"; done < "$1" |
    xargs -P 100 -L1 bash -c 'echo "$(confirm_once "$1" "$BODY")" > "$WORK/s$0"'
  cat "$WORK"/s* | sort | uniq -c | tr '\n' ' '; echo
}
count() { cat "$WORK"/s* | grep -c "^$1$" || true; }
first=$(head -n $((N/2)) "$WORK/tok"); second=$(tail -n +$((N/2+1)) "$WORK/tok")
echo "$first" > "$WORK/tok1"; echo "$second" > "$WORK/tok2"
# Phase A: picker views and attempts before the room is on.
oha -z 12s -c 50 --no-tui -H "Host: $API_HOST" -H "Authorization: Bearer $(head -1 "$WORK/tok")" \
  "$BASE/branches/$BR/free?type=$T&day=$DAY" >/dev/null 2>&1 &
views=$!
storm "$WORK/tok1"; a409=$(count 409); a201=$(count 201)
wait "$views" || true
tok=$(head -1 "$WORK/tok")
for _ in $(seq 30); do
  api GET "/branches/$BR/waiting-room" "$tok" | grep -q '"active":true' && break; sleep 1
done
api GET "/branches/$BR/waiting-room" "$tok" | grep -q '"active":true' || fail "waiting room did not engage"
# Phase B: the room is on. Direct confirms are turned away before they can collide.
storm "$WORK/tok2"; b409=$(count 409); b429=$(count 429)
[ "$a409" -gt 0 ] || fail "phase A saw no 409 ($a201 x 201)"
[ "$b409" -eq 0 ] || fail "409 did not fall: $a409 before, $b409 with the room on"
[ "$b429" -gt 0 ] || fail "no request was sent to the waiting room"
# Free two bookings, queue ten customers, let the controller admit. Phase A booked only 10:00, so the 10:30 times
# were never taken: the room admits min(queued, free times). HELD + CONFIRMED must never exceed the times.
sql "update booking set status='CANCELLED' where id in (select id from booking where branch_id=$BR and status='CONFIRMED' order by id limit 2)"
QUEUED=10
still=$(sql "select count(*) from booking where branch_id=$BR and status='CONFIRMED'")
FREE=$((SLOTS - still)); WANT=$((QUEUED < FREE ? QUEUED : FREE))
head -n "$QUEUED" "$WORK/tok2" > "$WORK/q"
while read -r t; do api POST "/branches/$BR/waiting-room" "$t" "{\"typeId\":$T,\"day\":\"$DAY\"}" >/dev/null; done < "$WORK/q"
peak=0
for _ in $(seq 15); do
  busy=$(sql "select count(*) from booking where branch_id=$BR and status in ('HELD','CONFIRMED')"); [ "$busy" -gt "$peak" ] && peak=$busy; sleep 1
done
[ "$peak" -le "$SLOTS" ] || fail "HELD + CONFIRMED reached $peak with $SLOTS times"
held=$(sql "select count(*) from booking where branch_id=$BR and status='HELD'")
[ "$held" -eq "$WANT" ] || fail "expected $WANT holds (min of $QUEUED queued, $FREE free times), got $held"
# Holds that nobody confirms lapse and the sweeper cancels them.
sql "update booking set hold_expires_at = now() - interval '1 second' where branch_id=$BR and status='HELD'"
for _ in $(seq 15); do
  [ "$(sql "select count(*) from booking where branch_id=$BR and status='HELD' and hold_expires_at < now()")" -eq 0 ] && break; sleep 1
done
[ "$(sql "select count(*) from booking where branch_id=$BR and status='HELD' and hold_expires_at < now()")" -eq 0 ] || fail "expired holds not swept"
sql "update branch set waiting_room_mode = 'OFF' where id = $BR"
pass "hot: room engaged, 409 $a409 -> $b409 ($b429 x 429), peak $peak of $SLOTS times, $held holds admitted = min(queued, $FREE free times), expired holds swept"
