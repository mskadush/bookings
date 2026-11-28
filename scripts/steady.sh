#!/usr/bin/env bash
# T1 steady: 50 picker reads/s and 5 confirms/s through Traefik for DUR seconds. Pass: read p99 < 200 ms, no errors, all confirms 201.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
DUR=${STEADY_DUR:?}
T=$(type_id 'Mortgage 30 min'); DAY=$(next_weekday 2); load_branches; DAY_END=$(date -u -d "$DAY +1 day" +%Y-%m-%dT00:00:00Z)
N=$((DUR*5))
"$HERE/tokens.sh" customer "$N" "steady-$RUN" > "$WORK/tok"
rtok=$(head -1 "$WORK/tok")
oha -z "${DUR}s" -q 50 -c 20 --no-tui -H "Host: $API_HOST" -H "Authorization: Bearer $rtok" \
  "$BASE/branches/${BRANCHES[0]}/free?type=$T&from=${DAY}T00:00:00Z&to=$DAY_END" > "$WORK/reads.txt" 2>&1 &
rp=$!
: > "$WORK/conf"
i=0
while read -r tok; do
  i=$((i+1)); b=${BRANCHES[i % 50]}; slot=$((i / 50))
  m=$(printf '%02d' $((slot * 30 % 60))); h=$((10 + slot / 2))
  ( s=$(confirm_once "$tok" "$(confirm_body "$b" "$T" "$(slot_start "$DAY" "$h:$m")")"); echo "$s" >> "$WORK/conf" ) &
  sleep 0.2
done < "$WORK/tok"
wait
p99=$(grep -E '99\.00%' "$WORK/reads.txt" | grep -oE '[0-9.]+ (ms|sec)' | head -1)
echo "reads p99: $p99"; grep -A8 'Status code distribution' "$WORK/reads.txt" || true
bad=$(oha_status < "$WORK/reads.txt" | grep -v '^200 ' || true)
[ -z "$bad" ] || fail "read errors: $bad"
case "$p99" in *" ms") ms=${p99% ms}; awk "BEGIN{exit !($ms < 200)}" || fail "p99 $p99 >= 200 ms";; *) fail "p99 $p99 not under 200 ms";; esac
nok=$(grep -c '^201$' "$WORK/conf" || true)
[ "$nok" -eq "$N" ] || fail "confirms: $nok of $N returned 201 ($(sort "$WORK/conf" | uniq -c | tr '\n' ' '))"
pass "steady: p99 $p99, $nok/$N confirms 201"
