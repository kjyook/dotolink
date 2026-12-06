#!/usr/bin/env bash
# Private fresh decision worker. Stdout contains only four closed lane outputs.
set -Eeuo pipefail
export GIT_NO_REPLACE_OBJECTS=1 CI=true pnpm_config_verify_deps_before_run=false
[ "$#" -eq 0 ] || { echo "usage: $0" >&2; exit 2; }
trap 'exit 1' ERR
REQUESTED_MODE=check
emit_mode() { :; }
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/prepare-current-plan.sh" >&2
source "$HARNESS_DIR/execute-current-plan.sh"
prepare_ci_plan >&2
run_guarded node "$HARNESS_DIR/ci-lanes.mjs" compare "$TMP_DIR/ci-hints" >&2
run_guarded node "$HARNESS_DIR/ci-application-reuse.mjs" resolve "$TMP_DIR"
assert_identity >&2
