#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 4 ]; then
  echo "usage: $0 <comparison-base> <paths.nul> <surfaces> <bootstrap-state>" >&2
  exit 2
fi
ROOT_DIR="${PINPOP_ROOT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
cd "$ROOT_DIR"
exec node scripts/harness/validate-pr-lifecycle.mjs "$@"
