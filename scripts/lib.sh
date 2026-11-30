# Shared helpers. Needs: bash, curl, oha, psql. Stack from compose.yaml on this host.
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(dirname "$HERE")
# Settings come from scripts/local.env and the stack's .env; an exported variable wins. None has an inline fallback.
for f in "$HERE/local.env" "$ROOT/.env"; do
  while IFS='=' read -r k v; do
    case "$k" in ''|'#'*) continue;; esac
    [ -n "${!k+x}" ] || export "$k=$v"
  done < "$f"
done
: "${BASE:?}" "${API_HOST:?}" "${IDP:?}" "${WM:?}" "${PGCONN_HOSTS:?}" "${PG_PASSWORD:?}"
PGCONN="$PGCONN_HOSTS user=postgres dbname=booking password=$PG_PASSWORD target_session_attrs=read-write connect_timeout=3"
WORK=${WORK:-$(mktemp -d)}   # scratch directory, not a setting
RUN=${RUN:-$(date +%s)}      # run label

sql() { psql "$PGCONN" -v ON_ERROR_STOP=1 -Atq -c "$1"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
pass() { echo "PASS: $*"; }

# next_weekday N -> Nth weekday after today (N>=1), as YYYY-MM-DD
next_weekday() { local n=$1 d=0 t; while [ "$n" -gt 0 ]; do d=$((d+1)); t=$(date -u -d "+$d day" +%u); [ "$t" -le 5 ] && n=$((n-1)); done; date -u -d "+$d day" +%F; }
# slot_start DAY HH:MM -> UTC instant (the first 49 branches, but every fifth, are Europe/London; 10:00Z is inside hours all year)
slot_start() { date -u -d "$1 $2" +%Y-%m-%dT%H:%M:%SZ; }

type_id() { sql "select id from appointment_type where name='$1'"; }
# load_branches -> BRANCHES: seed branch ids in name order (Branch 01 first), so scripts pick "branch N" by row order
load_branches() { mapfile -t BRANCHES < <(sql "select id from branch where name like 'Branch %' order by name"); }

# jwt_sub TOKEN -> sub claim
jwt_sub() { local p=${1#*.}; p=${p%%.*}; p=$(printf '%s' "$p" | tr '_-' '/+'); while [ $(( ${#p} % 4 )) -ne 0 ]; do p="$p="; done
  printf '%s' "$p" | base64 -d 2>/dev/null | grep -o '"sub":"[^"]*"' | cut -d'"' -f4; }

# confirm_body BRANCH TYPE START
confirm_body() { printf '{"branchId":"%s","typeId":"%s","start":"%s"}' "$1" "$2" "$3"; }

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
