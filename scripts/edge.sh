#!/usr/bin/env bash
# Routing by tenant. A bank-uk token lands in uk, a bank-de token in de, an unknown tenant gets 403, and a region
# refuses a token homed elsewhere even when the edge is bypassed. Needs scripts/up.sh (both regions).
set -euo pipefail
. "$(dirname "$0")/lib.sh"
pg() { ( REGION=$1; unset PGCONN WM; . "$HERE/lib.sh"; sql "$2" ); }
uk=$(BANK=bank-uk "$HERE/tokens.sh" customer 1 "edge-uk-$RUN"); de=$(BANK=bank-de "$HERE/tokens.sh" customer 1 "edge-de-$RUN")
T=$(type_id 'Mortgage 30 min'); DAY=$(next_weekday 4)
body() { confirm_body 1 "$T" "$(slot_start "$DAY" "$1")"; }
[ "$(confirm_once "$uk" "$(body 10:00)")" = 201 ] || fail "uk customer confirm"
[ "$(confirm_once "$de" "$(body 10:30)")" = 201 ] || fail "de customer confirm"
sub_uk=$(jwt_sub "$uk"); sub_de=$(jwt_sub "$de")
[ "$(pg uk "select count(*) from customer where external_subject='$sub_uk'")" = 1 ] || fail "uk customer not in the uk database"
[ "$(pg de "select count(*) from customer where external_subject='$sub_de'")" = 1 ] || fail "de customer not in the de database"
[ "$(pg uk "select count(*) from customer where external_subject='$sub_de'")" = 0 ] || fail "de customer leaked into uk"
[ "$(pg de "select count(*) from customer where external_subject='$sub_uk'")" = 0 ] || fail "uk customer leaked into de"
b64() { printf '%s' "$1" | base64 | tr '+/' '-_' | tr -d '=\n'; }
stranger="$(b64 '{"alg":"none"}').$(b64 '{"sub":"x","tenant":"bank-fr"}')."
[ "$(confirm_once "$stranger" "$(body 11:00)")" = 403 ] || fail "unknown tenant is not 403"
direct=$(curl -s -o /dev/null -w '%{http_code}' -H "Host: $API_HOST" -H "Authorization: Bearer $de" \
  "http://127.0.0.1:$(BANK=bank-uk REGION=uk rv TRAEFIK_PORT)/branches/1/free?type=$T&day=$DAY")
[ "$direct" = 401 ] || fail "uk accepted a de token directly: $direct"
pass "edge: tenants routed to their region, unknown tenant 403, a region refuses another region's tenant (401)"
