#!/usr/bin/env bash
set -euo pipefail
[ "$#" -eq 0 ] || { echo "usage: $0" >&2; exit 2; }
ROOT_DIR="${PINPOP_ROOT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
cd "$ROOT_DIR"
exec node scripts/harness/validate-work-items.mjs
