#!/usr/bin/env bash
set -euo pipefail

TEST_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
HARNESS_DIR="$(cd "$TEST_DIR/.." && pwd)"
ROOT_DIR="${PINPOP_ROOT_DIR:-$(cd "$HARNESS_DIR/../.." && pwd)}"
cd "$ROOT_DIR"

for command_name in git node cmp sed grep; do
  command -v "$command_name" >/dev/null 2>&1 || {
    echo "error: required command not found: $command_name" >&2
    exit 1
  }
done

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/pinpop-policy-tests.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
passed=0
source "$TEST_DIR/lib.sh"

core_groups=(classifier current-content legacy-compatibility secret-scanning)
full_groups=(classifier backend-selection shared-selection spec-selection current-content legacy-compatibility secret-scanning lifecycle-v2 artifact-validation execution-v2 public-interface dispatcher)
available_groups=("${full_groups[@]}")

if [ "$#" -eq 0 ]; then
  set -- "${core_groups[@]}"
elif [ "$#" -eq 1 ] && [ "$1" = "full" ]; then
  set -- "${full_groups[@]}"
elif [ "$#" -eq 2 ] && [ "$1" = "focused" ]; then
  [ -f "$2" ] || { echo "error: focused path dataset not found: $2" >&2; exit 1; }
  group_output="$(node "$HARNESS_DIR/select-policy-checks.mjs" "$2")" || exit 1
  set --
  while IFS= read -r group; do
    [ -z "$group" ] || set -- "$@" "$group"
  done <<<"$group_output"
fi

selected=()
for group in "$@"; do
  [ -n "$group" ] || { echo "error: empty harness policy test group" >&2; exit 2; }
  case " ${selected[*]-} " in
    *" $group "*) continue ;;
  esac
  selected+=("$group")
done
# Bash 3.2 treats an empty array as unset under nounset.
for group in ${selected[@]+"${selected[@]}"}; do
  case " ${available_groups[*]} " in
    *" $group "*) ;;
    *) echo "error: unknown harness policy test group: $group" >&2; exit 2 ;;
  esac
  echo "policy group: $group"
  source "$TEST_DIR/$group.sh"
done

echo "harness policy tests passed ($passed cases; groups: ${selected[*]-})"
