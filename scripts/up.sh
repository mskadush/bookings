#!/usr/bin/env bash
# up.sh [REGION...]   (default: uk de)  Edge first (it owns the network), then one compose project per region.
set -euo pipefail
. "$(dirname "$0")/lib.sh"
[ $# -gt 0 ] || set -- uk de
docker compose -p booking-edge -f "$ROOT/compose.edge.yaml" --env-file "$ROOT/.env" up -d --build --wait
for r in "$@"; do REGION=$r; echo "== region $r"; rc up -d --build --wait; done
