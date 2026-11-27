#!/usr/bin/env bash
# Residency. Personal data stays in its country: each region's mail leaves from its own account, the edge logs and
# the directory hold no personal data, and the only things the regions share are IDs. Needs scripts/up.sh.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
wm() { ( REGION=$1; unset WM; . "$HERE/lib.sh"; curl -sf -X DELETE "$WM/__admin/requests" >/dev/null 2>&1 || true; echo "$WM" ); }
sent() { curl -sf "$1/__admin/requests" | grep -o '"from":{"email":"[^"]*"' | sort -u; }
wm_uk=$(wm uk); wm_de=$(wm de)
T=$(type_id 'Mortgage 30 min'); DAY=$(next_weekday 4)
uk=$(BANK=bank-uk "$HERE/tokens.sh" customer 1 "res-uk-$RUN"); de=$(BANK=bank-de "$HERE/tokens.sh" customer 1 "res-de-$RUN")
[ "$(confirm_once "$uk" "$(confirm_body 1 "$T" "$(slot_start "$DAY" 10:00)")")" = 201 ] || fail "uk confirm"
[ "$(confirm_once "$de" "$(confirm_body 1 "$T" "$(slot_start "$DAY" 10:00)")")" = 201 ] || fail "de confirm (own region, same time)"
for _ in $(seq 30); do [ -n "$(sent "$wm_uk")" ] && [ -n "$(sent "$wm_de")" ] && break; sleep 1; done
[ "$(sent "$wm_uk")" = '"from":{"email":"booking@bank-uk.test"' ] || fail "uk mail not from the uk account: $(sent "$wm_uk")"
[ "$(sent "$wm_de")" = '"from":{"email":"booking@bank-de.test"' ] || fail "de mail not from the de account: $(sent "$wm_de")"
! grep -q '@' "$ROOT/infra/edge/directory.json" || fail "the directory holds an address"
leaks=$(docker compose -p booking-edge -f "$ROOT/compose.edge.yaml" logs edge | grep -c '@' || true)
[ "$leaks" -eq 0 ] || fail "edge log lines with an '@': $leaks"
pass "residency: two regions booked the same time independently, mail from each regional account, edge log and directory hold no personal data"
