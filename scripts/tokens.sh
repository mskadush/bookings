#!/usr/bin/env bash
# tokens.sh customer N [PREFIX]   -> N customer tokens, one per line (subject = PREFIX-i)
# tokens.sh staff [SUBJECT...]    -> one staff token per subject (default staff-1-1: manager of branch 1 in the seed)
set -euo pipefail
. "$(dirname "$0")/lib.sh"
# BANK=bank-de mints for the German bank (issuers customer-de, staff-de); tokens carry tenant (customer) / bank (staff) = the bank.
mint() { # issuer client_id ; Host header makes the iss match the browser-facing issuer the API checks
  curl -sf -H "Host: idp.localhost:8000" -d "grant_type=client_credentials&client_id=$2&client_secret=x" \
    "$IDP/$(idp_issuer "$1")/token" | grep -o '"access_token" *: *"[^"]*"' | cut -d'"' -f4
}
export -f mint idp_issuer; export IDP BANK
case "${1:-}" in
  customer) n=${2:?count}; p=${3:-cust-$RUN}
    seq 1 "$n" | xargs -P 16 -I{} bash -c 'mint customer "'"$p"'-{}"' ;;
  staff) shift; [ $# -gt 0 ] || set -- staff-1-1; for s in "$@"; do mint staff "$s"; done ;;
  *) echo "usage: $0 customer N [prefix] | staff [subject...]" >&2; exit 2 ;;
esac
