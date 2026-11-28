#!/usr/bin/env bash
# Double-booking storm: 500 parallel `oha -n 1`, distinct customers, one advisor, one time.
# Pass: exactly one 201, the rest 409, one booking, one outbox row, one email.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
load_branches; N=${STORM_N:?}; BR=${BRANCHES[0]}
T=$(type_id 'Mortgage 30 min'); DAY=$(next_weekday 3); START=$(slot_start "$DAY" 10:00)
# leave exactly one advisor with the Mortgage skill in the branch (reset.sh restores the seed)
sql "delete from advisor_skill where skill_id=(select skill_id from appointment_type where id='$T')
     and advisor_id in (select id from advisor where branch_id='$BR')
     and advisor_id <> (select a.id from advisor a join advisor_skill s on s.advisor_id=a.id
                        where a.branch_id='$BR' and s.skill_id=(select skill_id from appointment_type where id='$T')
                        order by a.id limit 1)"
"$HERE/tokens.sh" customer "$N" "storm-$RUN" > "$WORK/tok"
BODY=$(confirm_body "$BR" "$T" "$START")
export BASE API_HOST BODY WORK; export -f confirm_once oha_status
i=0; while read -r t; do i=$((i+1)); echo "$i $t"; done < "$WORK/tok" |
  xargs -P "$N" -L1 bash -c 'echo "$(confirm_once "$1" "$BODY")" > "$WORK/s$0"' 
cat "$WORK"/s* | sort | uniq -c
c201=$(cat "$WORK"/s* | grep -c '^201$' || true); c409=$(cat "$WORK"/s* | grep -c '^409$' || true)
[ "$c201" -eq 1 ] || fail "expected one 201, got $c201"
[ "$c409" -eq $((N-1)) ] || fail "expected $((N-1)) x 409, got $c409"
nb=$(sql "select count(*) from booking where branch_id='$BR' and lower(period)='$START' and status<>'CANCELLED'")
[ "$nb" -eq 1 ] || fail "bookings at that time: $nb"
no=$(sql "select count(*) from outbox")
[ "$no" -eq 1 ] || fail "outbox rows: $no"
for _ in $(seq 30); do [ "$(mail_count)" -ge 1 ] && break; sleep 1; done
sleep 3; m=$(mail_count)
[ "$m" -eq 1 ] || fail "emails received: $m"
pass "storm: one 201, $c409 x 409, one outbox row, one email"
