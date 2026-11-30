#!/usr/bin/env bash
# Renders every .d2 under docs/ to a .svg beside it, with fixed flags so output is reproducible.
# Pinned: d2 v0.10.0, layout elk (TALA is not licensed), theme 0, padding 40.
set -euo pipefail
WANT=0.10.0
have=$(d2 --version 2>/dev/null | sed 's/^v//') || { echo "d2 not found; install v$WANT" >&2; exit 1; }
[ "$have" = "$WANT" ] || { echo "d2 v$have installed, v$WANT required" >&2; exit 1; }
cd "$(dirname "$0")/.."
find docs -name '*.d2' | sort | while read -r f; do
  d2 --layout=elk --theme=0 --pad=40 "$f" "${f%.d2}.svg"
done
