#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="${PINPOP_ROOT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
cd "$ROOT_DIR"

if [ "$#" -ne 1 ]; then
  echo "usage: $0 <base-ref>" >&2
  exit 2
fi

BASE_REF="$1"
if ! git rev-parse --verify --quiet "$BASE_REF^{commit}" >/dev/null; then
  echo "error: base ref not found: $BASE_REF" >&2
  exit 1
fi

if ! git cat-file -e "$BASE_REF:docs/harness/sdd.md" 2>/dev/null \
  && ! git cat-file -e "$BASE_REF:scripts/harness/pre-pr-check.sh" 2>/dev/null; then
  echo "initial"
else
  echo "established"
fi
