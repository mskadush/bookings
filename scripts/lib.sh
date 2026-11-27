# Shared helpers. Needs: bash, curl, oha, psql. Stacks from compose.edge.yaml and compose.yaml (one per region) on this host.
# REGION (default uk) picks the regional stack the helpers talk to; BANK (default bank-<region>) picks the token tenant.
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(dirname "$HERE")
REGION=${REGION:-uk}
BANK=${BANK:-bank-$REGION}
rv() { grep -E "^$1=" "$ROOT/infra/regions/$REGION.env" | cut -d= -f2-; }
BASE=${BASE:-http://127.0.0.1:8000}
API_HOST=${API_HOST:-api.localhost}
IDP=${IDP:-http://127.0.0.1:8081}
WM=${WM:-http://127.0.0.1:$(rv WIREMOCK_PORT)}
PGCONN=${PGCONN:-host=127.0.0.1,127.0.0.1,127.0.0.1 port=$(rv PG1_PORT),$(rv PG2_PORT),$(rv PG3_PORT) user=postgres dbname=booking password=${PG_PASSWORD:-booking-local} target_session_attrs=read-write connect_timeout=3}
# rc ARGS -> docker compose for this region's project
rc() { docker compose -p "booking-$REGION" -f "$ROOT/compose.yaml" --env-file "$ROOT/.env" --env-file "$ROOT/infra/regions/$REGION.env" "$@"; }
# idp_issuer KIND -> mock-idp issuer id of this bank (customer, staff; customer-de, staff-de)
idp_issuer() { case $BANK in bank-de) echo "$1-de" ;; *) echo "$1" ;; esac; }
# api METHOD PATH TOKEN [BODY] -> prints "STATUS BODY" through the edge
api() { local m=$1 p=$2 t=$3 b=${4:-}; if [ -n "$b" ]; then
    curl -s -o - -w ' %{http_code}' -X "$m" -H "Host: $API_HOST" -H "Authorization: Bearer $t" -H 'Content-Type: application/json' -d "$b" "$BASE$p"
  else curl -s -o - -w ' %{http_code}' -X "$m" -H "Host: $API_HOST" -H "Authorization: Bearer $t" "$BASE$p"; fi; }
WORK=${WORK:-$(mktemp -d)}
RUN=${RUN:-$(date +%s)}

sql() { psql "$PGCONN" -v ON_ERROR_STOP=1 -Atq -c "$1"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
pass() { echo "PASS: $*"; }

# next_weekday N -> Nth weekday after today (N>=1), as YYYY-MM-DD
next_weekday() { local n=$1 d=0 t; while [ "$n" -gt 0 ]; do d=$((d+1)); t=$(date -u -d "+$d day" +%u); [ "$t" -le 5 ] && n=$((n-1)); done; date -u -d "+$d day" +%F; }
# slot_start DAY HH:MM -> UTC instant (branches 1..49 non-multiples of 5 are Europe/London; 10:00Z is inside hours all year)
slot_start() { date -u -d "$1 $2" +%Y-%m-%dT%H:%M:%SZ; }

type_id() { sql "select id from appointment_type where name='$1'"; }

# jwt_sub TOKEN -> sub claim
jwt_sub() { local p=${1#*.}; p=${p%%.*}; p=$(printf '%s' "$p" | tr '_-' '/+'); while [ $(( ${#p} % 4 )) -ne 0 ]; do p="$p="; done
  printf '%s' "$p" | base64 -d 2>/dev/null | grep -o '"sub":"[^"]*"' | cut -d'"' -f4; }

# confirm_body BRANCH TYPE START
confirm_body() { printf '{"branchId":%s,"typeId":%s,"start":"%s"}' "$1" "$2" "$3"; }

# oha_status: reads oha text output, prints "CODE COUNT" lines (000 = transport errors)
oha_status() { grep -oE '\[[0-9]{3}\] [0-9]+ responses' | sed -E 's/\[([0-9]+)\] ([0-9]+) responses/\1 \2/'; }

# confirm_once TOKEN BODY -> prints HTTP status (oha -n 1)
confirm_once() {
  local out; out=$(oha -n 1 --no-tui -m POST -H "Host: $API_HOST" -H "Authorization: Bearer $1" \
    -H 'Content-Type: application/json' -d "$2" "$BASE/bookings" 2>&1)
  local s; s=$(printf '%s\n' "$out" | oha_status | head -1 | cut -d' ' -f1)
  echo "${s:-000}"
}

# mail_count -> emails WireMock received
mail_count() { curl -sf -X POST "$WM/__admin/requests/count" -H 'Content-Type: application/json' \
  -d '{"method":"POST","url":"/v3/mail/send"}' | grep -o '"count" *: *[0-9]*' | grep -o '[0-9]*$'; }
