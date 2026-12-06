#!/usr/bin/env bash
# Private worker. Outputs are hints only; every worker prepares its own plan.
set -Eeuo pipefail
export GIT_NO_REPLACE_OBJECTS=1 CI=true pnpm_config_verify_deps_before_run=false
[ "$#" -eq 1 ] || { echo "usage: $0 <harness_policy|shared|web|native|backend|infra>" >&2; exit 2; }
case "$1" in harness_policy|shared|web|native|backend|infra) ;; *) echo 'error: unknown CI lane' >&2; exit 2 ;; esac
trap 'exit 1' ERR
LANE="$1"
REQUESTED_MODE=check
emit_mode() { :; }
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/prepare-current-plan.sh"
source "$HARNESS_DIR/execute-current-plan.sh"
prepare_ci_plan
run_guarded node "$HARNESS_DIR/ci-lanes.mjs" compare "$TMP_DIR/ci-hints"
if [ "$LANE" != harness_policy ]; then
  grep -Fxq "$LANE=true" "$TMP_DIR/ci-hints" || { echo 'error: unselected CI lane must be skipped' >&2; exit 1; }
fi
DEPENDENCIES_INSTALLED=0
if [ "${PINPOP_CI_PROVIDER:-actions}" != gocd ] && [ "$LANE" != harness_policy ] && [ "$LANE" != infra ] \
    && [ "${GITHUB_EVENT_NAME:-}" = pull_request ] && [ "${GITHUB_RUN_ATTEMPT:-}" = 1 ]; then
  # Optional evidence only. Do not wrap preparation or app execution in a
  # conditional/continue-on-error, which would suppress required failures.
  assert_identity
  if node "$HARNESS_DIR/ci-application-reuse.mjs" produce "$LANE" "$TMP_DIR" "${PINPOP_CI_APP_RECEIPT_PATH:-}"; then
    # Bind the producer's bytes, not a replacement written by an app command.
    snapshot_control_files "$PINPOP_CI_APP_RECEIPT_PATH"
    printf 'CI application receipt %s prepared\n' "$LANE"
  else
    printf 'CI application receipt %s unavailable; validation continues\n' "$LANE" >&2
  fi
  assert_identity
fi
case "$LANE" in
  harness_policy)
    run_documents
    run_quick_pipeline
    if [ "$MODE" = full ]; then run_full_parity; fi
    if [ "$MODE" != quick ]; then run_selected_policy; fi
    ;;
  infra) run_infra_plan ;;
  *) run_ci_application_lane "$LANE" ;;
esac
assert_identity
printf 'CI lane %s passed\n' "$LANE"
