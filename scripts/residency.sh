#!/usr/bin/env bash
# Residency. Personal data stays in its country: each region's mail leaves from its own account, the edge logs and
# the directory hold no personal data, and the only things the regions share are IDs. Needs scripts/up.sh.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
wm() { ( REGION=$1; unset WM; . "$HERE/lib.sh"; curl -sf -X DELETE "$WM/__admin/requests" >/dev/null 2>&1 || true; echo "$WM" ); }
# sent WIREMOCK_URL ADDRESS -> how many mails in that WireMock's journal came from ADDRESS. The journal keeps each body as an
# escaped JSON string, so a grep on the text never matches; WireMock's own count query parses the body instead.
sent() {
  curl -sf -X POST "$1/__admin/requests/count" -H 'Content-Type: application/json' \
    -d "{\"method\":\"POST\",\"bodyPatterns\":[{\"matchesJsonPath\":\"\$[?(@.from.email == '$2')]\"}]}" |
    sed -n 's/.*"count" *: *\([0-9]*\).*/\1/p'
}
wm_uk=$(wm uk); wm_de=$(wm de)
T=$(type_id 'Mortgage 30 min'); DAY=$(next_weekday 4)
uk=$(BANK=bank-uk "$HERE/tokens.sh" customer 1 "res-uk-$RUN"); de=$(BANK=bank-de "$HERE/tokens.sh" customer 1 "res-de-$RUN")
[ "$(confirm_once "$uk" "$(confirm_body 1 "$T" "$(slot_start "$DAY" 10:00)")")" = 201 ] || fail "uk confirm"
[ "$(confirm_once "$de" "$(confirm_body 1 "$T" "$(slot_start "$DAY" 10:00)")")" = 201 ] || fail "de confirm (own region, same time)"
failed=0
check() { # REGION OTHER_REGION -> that region's WireMock saw mail from its own account and none from the other's
  local wm own other
  eval "wm=\$wm_$1"; own="booking@bank-$1.test"; other="booking@bank-$2.test"
  for _ in $(seq 60); do [ "$(sent "$wm" "$own")" -ge 1 ] 2>/dev/null && break; sleep 1; done
  if [ "$(sent "$wm" "$own")" -ge 1 ] 2>/dev/null && [ "$(sent "$wm" "$other")" = 0 ]; then
    echo "ok: $1 mail from $own, none from $other"
  else
    echo "FAIL: $1 WireMock: $own x$(sent "$wm" "$own"), $other x$(sent "$wm" "$other")"; failed=1
  fi
}
check uk de; check de uk
[ "$failed" -eq 0 ] || fail "residency: see the lines above"
! grep -q '@' "$ROOT/infra/edge/directory.json" || fail "the directory holds an address"
leaks=$(docker compose -p booking-edge -f "$ROOT/compose.edge.yaml" logs edge | grep -c '@' || true)
[ "$leaks" -eq 0 ] || fail "edge log lines with an '@': $leaks"
pass "residency: two regions booked the same time independently, mail from each regional account, edge log and directory hold no personal data"
