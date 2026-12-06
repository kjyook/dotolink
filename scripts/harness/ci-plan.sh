#!/usr/bin/env bash
# Private CI producer. Only six bounded hints are written to stdout.
set -Eeuo pipefail
export GIT_NO_REPLACE_OBJECTS=1 CI=true pnpm_config_verify_deps_before_run=false
[ "$#" -eq 0 ] || { echo "usage: $0" >&2; exit 2; }
trap 'exit 1' ERR
REQUESTED_MODE=check
emit_mode() { :; }
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/prepare-current-plan.sh" >&2
source "$HARNESS_DIR/execute-current-plan.sh"
prepare_ci_plan >&2
assert_identity >&2
cat "$TMP_DIR/ci-hints"
