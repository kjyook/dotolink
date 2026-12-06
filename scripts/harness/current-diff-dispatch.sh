#!/usr/bin/env bash
set -euo pipefail
export GIT_NO_REPLACE_OBJECTS=1

if [ "$#" -ne 1 ]; then
  echo "usage: $0 <quick|scoped|full|check>" >&2
  exit 2
fi
REQUESTED_MODE="$1"
case "$REQUESTED_MODE" in
  quick|scoped|full|check) ;;
  *) echo "usage: $0 <quick|scoped|full|check>" >&2; exit 2 ;;
esac
set -E
trap 'exit 1' ERR

emit_mode() {
  if [ "$MODE_PRINTED" -eq 0 ]; then printf 'mode=%s\n' "$MODE" >&3; MODE_PRINTED=1; fi
}

source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/prepare-current-plan.sh"

source "$HARNESS_DIR/execute-current-plan.sh"

DEPENDENCIES_INSTALLED=0
prepare_current_plan
emit_mode
run_quick_pipeline
case "$MODE" in
  quick) ;;
  scoped)
    run_documents
    run_selected_policy
    run_application_plan
    run_infra_plan
    ;;
  full)
    run_full_corpus
    run_selected_policy
    run_application_plan
    run_infra_plan
    ;;
esac
assert_identity
echo "harness $MODE passed"
