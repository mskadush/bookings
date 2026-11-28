#!/usr/bin/env bash
# failover-report.sh WORK KILL1 KILL_TS TIMEOUT: reads WORK/log (start|end|sub|branch|slot|status), prints the figures
# from END times and, on a violation, a line starting FAIL (exit 1). No stack needed, so it can rerun on a saved log.
# Allowed non-201: 502/504 from the api1 kill, the one in-flight 500 spanning the Patroni kill, and 500u
# (500 database_unavailable) after it. No request may time out or outlast TIMEOUT.
set -euo pipefail
WORK=$1 kill1=$2 kill_ts=$3 TIMEOUT=$4
LOG="$WORK/log"
sort -t'|' -k2,2n "$LOG" > "$WORK/by-end"
first=$(awk -F'|' -v k="$kill_ts" '$2>=k && $6=="201" {print $2; exit}' "$WORK/by-end")
longest=$(awk -F'|' '{d=$2-$1; if (d>m) m=d} END{printf "%.1f", m}' "$LOG")
unavail=$(grep -c '|500u$' "$LOG" || true)
other5=$(awk -F'|' '$6 ~ /^5/ && $6 != "500u"' "$LOG" | wc -l)
timeouts=$(grep -c '|000$' "$LOG" || true)
echo "$(awk -v a="${first:-0}" -v k="$kill_ts" 'BEGIN{printf "%.1f", a-k}') s from the kill to the first 201 completing after it"
bad=$(awk -F'|' -v k1="$kill1" -v k="$kill_ts" '$6 != "201" && !((($6 == "502" || $6 == "504") && $1 >= k1 - 1 && $1 < k) || ($6 == "500" && $1 < k && $2 >= k - 1) || ($6 == "500u" && $2 >= k - 1))' "$LOG")
summary="longest request $longest s; database_unavailable 500s: $unavail; other 5xx: $other5; timeouts: $timeouts"
if [ -n "$bad" ]; then echo "$summary"; echo "FAIL unexpected non-201 answers: $(echo "$bad" | cut -d"|" -f1,6 | head -5 | tr '\n' ' ')"; exit 1; fi
if [ "$timeouts" -ne 0 ]; then echo "$summary"; echo "FAIL $timeouts requests hit the ${TIMEOUT}s client timeout"; exit 1; fi
if ! awk -v l="$longest" -v t="$TIMEOUT" 'BEGIN{exit !(l <= t)}'; then echo "$summary"; echo "FAIL a request lasted $longest s, past the ${TIMEOUT}s timeout"; exit 1; fi
echo "$summary"
