#!/usr/bin/env bash
# Private CI preflight. Stdout is only the Java hint, never validation evidence.
set -Eeuo pipefail
export GIT_NO_REPLACE_OBJECTS=1
[ "$#" -eq 0 ] || { echo "usage: $0" >&2; exit 2; }
trap 'exit 1' ERR
REQUESTED_MODE=check
emit_mode() { :; }
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/prepare-current-plan.sh" >&2
prepare_current_plan >&2
if [ "$MODE" = quick ]; then
  run_lifecycle_pipeline >&2
  assert_identity >&2
  select_spec_plan >&2
fi
run_guarded node "$HARNESS_DIR/validate-documents.mjs" \
  "$ROOT_DIR" "$COMPARISON_BASE" "$TMP_DIR/spec-input" "$TMP_DIR/spec-plan" >&2

if [ -n "${PINPOP_CI_PLAN_DIGEST_OUTPUT:-}" ]; then
  node "$HARNESS_DIR/post-merge-validation.mjs" plan-digest \
    "$TMP_DIR" "$PINPOP_CI_PLAN_DIGEST_OUTPUT" "$MODE" "$BREADTH" "$PROFILE_FILE" \
    "$REPOSITORY_SELECTED" "${BACKEND_AGGREGATE:-backend-aggregate=0}" \
    "$SHARED_EXPORTS" "$SHARED_SUBSUMED" >&2
fi

JAVA_REQUIRED=false
if [ "$MODE" != quick ] && [ "$BREADTH" != none ]; then
  if [ "$REPOSITORY_SELECTED" = repository=1 ]; then
    JAVA_REQUIRED=true
  fi
  while IFS= read -r profile; do
    if [ "$profile" = backend-v2 ]; then JAVA_REQUIRED=true; fi
  done <"$PROFILE_FILE"
fi
assert_identity >&2
printf 'java=%s\n' "$JAVA_REQUIRED"
