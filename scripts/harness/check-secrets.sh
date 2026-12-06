#!/usr/bin/env bash
set -euo pipefail
export GIT_NO_REPLACE_OBJECTS=1

if [ "$#" -ne 0 ]; then
  echo "usage: $0" >&2
  exit 2
fi

HARNESS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="${PINPOP_ROOT_DIR:-$(cd "$HARNESS_DIR/../.." && pwd)}"
BASE_INPUT="${PINPOP_BASE_REF:-origin/develop}"
ROOT_DIR="$(cd "$ROOT_DIR" && pwd -P)"
cd "$ROOT_DIR"

for git_context in GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE GIT_OBJECT_DIRECTORY GIT_ALTERNATE_OBJECT_DIRECTORIES GIT_COMMON_DIR; do
  if [ -n "${!git_context+x}" ]; then
    echo "error: alternate Git context is not allowed: $git_context" >&2
    exit 1
  fi
done
if ! git_top="$(git rev-parse --show-toplevel 2>/dev/null)"; then
  echo "error: secret scan root is not a Git worktree" >&2
  exit 1
fi
git_top="$(cd "$git_top" && pwd -P)"
[ "$git_top" = "$ROOT_DIR" ] || {
  echo "error: secret scan root must equal the physical Git worktree root" >&2
  exit 1
}
grafts_file="$(git rev-parse --git-path info/grafts 2>/dev/null)"
[ ! -s "$grafts_file" ] || {
  echo "error: legacy Git grafts are not allowed" >&2
  exit 1
}

for command_name in git node; do
  command -v "$command_name" >/dev/null 2>&1 || {
    echo "error: required command not found: $command_name" >&2
    exit 1
  }
done
if ! endpoint="$(git rev-parse --verify "$BASE_INPUT^{commit}" 2>/dev/null)"; then
  echo "error: secret-scan base ref does not resolve: $BASE_INPUT" >&2
  exit 1
fi
if ! comparison_base="$(git merge-base "$endpoint" HEAD 2>/dev/null)" \
  || [ -z "$comparison_base" ]; then
  echo "error: cannot calculate secret-scan comparison base" >&2
  exit 1
fi

TMP_ROOT="${TMPDIR:-/tmp}"
TMP_DIR="$(mktemp -d "$TMP_ROOT/pinpop-secret-scan.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT HUP INT TERM
committed="$TMP_DIR/committed.nul"
staged="$TMP_DIR/staged.nul"
unstaged="$TMP_DIR/unstaged.nul"
untracked="$TMP_DIR/untracked.nul"
git diff --no-ext-diff --no-textconv --no-renames --name-only -z "$comparison_base"..HEAD -- >"$committed"
git diff --cached --no-ext-diff --no-textconv --no-renames --name-only -z HEAD -- >"$staged"
git diff --no-ext-diff --no-textconv --no-renames --name-only -z -- >"$unstaged"
git ls-files --others --exclude-standard -z -- >"$untracked"

node "$HARNESS_DIR/secret-scan.mjs" \
  "$ROOT_DIR" "$comparison_base" "$committed" "$staged" "$unstaged" "$untracked"
