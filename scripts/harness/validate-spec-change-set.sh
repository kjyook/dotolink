#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "usage: $0 <changed-paths-file> <changed-specs-file>" >&2
  exit 2
fi

CHANGED_PATHS="$1"
CHANGED_SPECS="$2"

[ -f "$CHANGED_PATHS" ] || { echo "error: changed paths file not found: $CHANGED_PATHS" >&2; exit 1; }

grep -E '^docs/specs/features/[^/]+/spec\.md$' "$CHANGED_PATHS" \
  | sort -u >"$CHANGED_SPECS" || true

changed_spec_count="$(grep -c . "$CHANGED_SPECS" || true)"
if [ "$changed_spec_count" -gt 1 ]; then
  echo "error: one PR may advance only one feature spec lifecycle; use one multi-surface spec or split the PR" >&2
  exit 1
fi
