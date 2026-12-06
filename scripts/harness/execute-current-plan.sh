#!/usr/bin/env bash
# Private execution functions; preparation and the caller own the frozen plan.
[ "${BASH_SOURCE[0]}" != "$0" ] || {
  echo "error: execute-current-plan.sh must be sourced by a harness entrypoint" >&2
  exit 2
}

run_quick_pipeline() {
  if [ "$MODE" != "full" ]; then
    run_guarded node "$HARNESS_DIR/select-quick-checks.mjs" "$TMP_DIR/paths.nul" "$TMP_DIR/quick-checks" "$REQUESTED_MODE" "$TMP_DIR/impact.json"
    snapshot_control_files "$TMP_DIR/quick-checks"
    local quick_parity='' quick_policy='' quick_line='' quick_line_count=0
    while IFS= read -r quick_line; do
      quick_line_count=$((quick_line_count + 1))
      case "$quick_line_count" in
        1) quick_parity="$quick_line" ;;
        2) quick_policy="$quick_line" ;;
        *) echo "error: invalid focused quick-check selection" >&2; return 1 ;;
      esac
    done <"$TMP_DIR/quick-checks"
    [ "$quick_line_count" -eq 2 ] \
      && { [ "$quick_parity" = 'parity=0' ] || [ "$quick_parity" = 'parity=1' ]; } \
      && { [ "$quick_policy" = 'policy=0' ] || [ "$quick_policy" = 'policy=1' ]; } || {
      echo "error: invalid focused quick-check selection" >&2
      return 1
    }
    if [ "$quick_parity" = 'parity=1' ]; then
      PINPOP_BASE_REF="$COMPARISON_BASE" \
      PINPOP_COMMITTED_DATASET="$TMP_DIR/committed.nul" \
      PINPOP_STAGED_DATASET="$TMP_DIR/staged.nul" \
      PINPOP_UNSTAGED_DATASET="$TMP_DIR/unstaged.nul" \
      PINPOP_UNTRACKED_DATASET="$TMP_DIR/untracked.nul" \
        run_guarded bash "$HARNESS_DIR/check-agent-parity.sh"
    fi
    if [ "$MODE" = quick ] && [ "$quick_policy" = 'policy=1' ]; then
      run_guarded node --input-type=module - "$HARNESS_DIR/select-policy-checks.mjs" "$TMP_DIR/paths.nul" "$TMP_DIR/impact.json" "$TMP_DIR/quick-policy-args" <<'JS'
import { readFileSync, writeFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
const { selectPolicy, policyArguments, readPolicyPaths } = await import(pathToFileURL(process.argv[2]));
const args = policyArguments(selectPolicy(readPolicyPaths(process.argv[3]), { quick: true, contributions: JSON.parse(readFileSync(process.argv[4], 'utf8')).contributions }));
writeFileSync(process.argv[5], args.length ? args.join('\n') + '\n' : '');
JS
      snapshot_control_files "$TMP_DIR/quick-policy-args"
      local group
      local -a quick_args=()
      while IFS= read -r group; do [ -z "$group" ] || quick_args+=("$group"); done <"$TMP_DIR/quick-policy-args"
      if [ "${#quick_args[@]}" -gt 0 ]; then run_guarded bash "$HARNESS_DIR/test-policy.sh" "${quick_args[@]}"; fi
    fi
  fi
}

run_selected_policy() {
  local group
  local -a policy_args=()
  while IFS= read -r group; do
    [ -z "$group" ] || policy_args+=("$group")
  done <"$TMP_DIR/spec-plan/policy-args"
  if [ "${#policy_args[@]}" -gt 0 ]; then
    if node -e 'process.exit(JSON.parse(require("fs").readFileSync(process.argv[1])).policyReuse ? 0 : 1)' "$TMP_DIR/spec-plan/plan.json"; then
      run_guarded node "$HARNESS_DIR/policy-reuse.mjs" prepare "$TMP_DIR/policy-context.json" \
        "$ROOT_DIR" "$TMP_DIR/spec-plan/plan.json" "$TMP_DIR/identity-before" \
        "$IDENTITY_BASE_INPUT" "$TRUSTED_ENDPOINT" "$CANDIDATE_HEAD" "$TRUSTED_MAIN" "${CONTROL_FILES[@]}"
      snapshot_control_files "$TMP_DIR/policy-context.json"
      run_guarded node "$HARNESS_DIR/policy-reuse.mjs" run "$TMP_DIR/policy-context.json"
    else
      run_guarded bash "$HARNESS_DIR/test-policy.sh" "${policy_args[@]}"
    fi
  fi
}

install_once() {
  if [ "${DEPENDENCIES_INSTALLED:-0}" -eq 0 ]; then
    run_guarded pnpm install --frozen-lockfile --ignore-scripts
    DEPENDENCIES_INSTALLED=1
  fi
}

has_profile() { grep -Fxq "$1" "$PROFILE_FILE"; }

run_non_backend_profiles() {
  local aggregate="$1" shared=0 web=0 native=0
  [ "$SHARED_EXPORTS" != exports=1 ] || shared=1
  if has_profile web-v1; then web=1; fi
  if has_profile native-v1; then native=1; fi
  if [ "$aggregate" -eq 1 ]; then
    if [ "$shared" -eq 1 ] && [ "$SHARED_SUBSUMED" != subsumed=1 ]; then
      run_application_guarded pnpm --dir frontend/apps/web exec tsc --noEmit -p ../../packages/shared/tsconfig.json
      run_application_guarded pnpm run map:shared:test
      TURBO_FORCE=true run_application_guarded pnpm run web:typecheck
      TURBO_FORCE=true run_application_guarded pnpm run native:typecheck
    fi
    TURBO_FORCE=true run_application_guarded pnpm run frontend:verify
    if [ "$shared" -eq 1 ]; then
      run_application_guarded node scripts/harness/select-shared-checks.mjs validate-exports
    fi
    return 0
  fi
  if [ "$shared" -eq 1 ]; then
    run_application_guarded pnpm --dir frontend/apps/web exec tsc --noEmit -p ../../packages/shared/tsconfig.json
    run_application_guarded pnpm run map:shared:test
    run_application_guarded node scripts/harness/select-shared-checks.mjs validate-exports
  fi
  if [ "$web" -eq 1 ]; then run_application_guarded pnpm run web:lint; fi
  if [ "$shared" -eq 1 ]; then
    TURBO_FORCE=true run_application_guarded pnpm run web:typecheck
  elif [ "$web" -eq 1 ]; then
    run_application_guarded pnpm run web:typecheck
  fi
  if [ "$web" -eq 1 ]; then
    run_application_guarded pnpm run web:build
    run_application_guarded pnpm run map:web:test
  fi
  if [ "$shared" -eq 1 ]; then
    TURBO_FORCE=true run_application_guarded pnpm run native:typecheck
  elif [ "$native" -eq 1 ]; then
    run_application_guarded pnpm run native:typecheck
  fi
  if [ "$native" -eq 1 ]; then run_application_guarded pnpm run map:native:test; fi
}

run_backend_focused() {
  local selector selector_count=0
  local -a argv=(./backend/gradlew -p backend test)
  while IFS= read -r selector; do
    [ -n "$selector" ] || continue
    argv+=(--tests "$selector")
    selector_count=$((selector_count + 1))
  done <"$TMP_DIR/backend-selectors"
  [ "$selector_count" -gt 0 ] && [ "$selector_count" -le 32 ] || {
    echo "error: Backend focused plan requires 1..32 selectors" >&2
    return 1
  }
  argv+=(--console=plain)
  run_application_guarded "${argv[@]}"
}

run_application_plan() {
  [ "$BREADTH" != "none" ] || return 0
  local has_backend=0 has_non_backend=0 aggregate=0 repository=0
  if has_profile backend-v2; then has_backend=1; fi
  if grep -qv '^backend-v2$' "$PROFILE_FILE"; then has_non_backend=1; fi
  if [ "$REPOSITORY_SELECTED" = repository=1 ]; then
    repository=1; aggregate=1
  elif has_profile shared-v1; then
    aggregate=1
  fi
  if [ "$BREADTH" = "aggregate" ] || [ "$has_non_backend" -eq 1 ]; then install_once; fi
  if [ "$repository" -eq 1 ] || [ "$has_non_backend" -eq 1 ]; then
    run_non_backend_profiles "$aggregate"
  fi
  if [ "$repository" -eq 1 ] || { [ "$BREADTH" = "aggregate" ] && [ "$has_backend" -eq 1 ]; }; then
    run_application_guarded pnpm run be:check
  elif [ "$BREADTH" = "focused" ] && [ "$has_backend" -eq 1 ]; then
    run_backend_focused
  fi
}

run_infra_plan() {
  local id
  while IFS= read -r id; do
    [ -z "$id" ] || run_guarded node "$HARNESS_DIR/run-infra-check.mjs" "$id"
  done <"$TMP_DIR/spec-plan/infra-checks"
}

run_documents() {
  run_guarded node "$HARNESS_DIR/validate-documents.mjs" "$ROOT_DIR" "$COMPARISON_BASE" "$TMP_DIR/spec-input" "$TMP_DIR/spec-plan"
}

run_full_corpus() {
  run_documents
  run_full_parity
}

run_full_parity() {
  PINPOP_BASE_REF="$COMPARISON_BASE" \
  PINPOP_COMMITTED_DATASET="$TMP_DIR/committed.nul" \
  PINPOP_STAGED_DATASET="$TMP_DIR/staged.nul" \
  PINPOP_UNSTAGED_DATASET="$TMP_DIR/unstaged.nul" \
  PINPOP_UNTRACKED_DATASET="$TMP_DIR/untracked.nul" \
    run_guarded bash "$HARNESS_DIR/check-agent-parity.sh"
}

# CI gets exact event refs directly from workflow context, not producer output.
prepare_ci_plan() {
  [[ "${PINPOP_CI_EXPECTED_HEAD:-}" =~ ^[0-9a-f]{40}$ ]] \
    && [[ "$BASE_INPUT" =~ ^[0-9a-f]{40}$ ]] \
    && [ "$CANDIDATE_HEAD" = "$PINPOP_CI_EXPECTED_HEAD" ] \
    && [ "$TRUSTED_ENDPOINT" = "$BASE_INPUT" ] || {
    echo 'error: CI requires exact checkout and event base SHAs' >&2; return 1;
  }
  local dataset
  for dataset in staged unstaged untracked; do
    [ ! -s "$TMP_DIR/$dataset.nul" ] || { echo 'error: CI requires a clean checkout' >&2; return 1; }
  done
  prepare_current_plan
  if [ "$MODE" = quick ]; then
    run_lifecycle_pipeline
    assert_identity
    select_spec_plan
  fi
  # Common safety/approved selection stays fresh here. Semantic documents,
  # parity and the selected policy suite are owned by the policy worker.
  run_guarded node "$HARNESS_DIR/ci-lanes.mjs" prepare "$TMP_DIR" "$ROOT_DIR" >"$TMP_DIR/ci-hints"
  snapshot_control_files "$TMP_DIR/ci-hints"
}

run_ci_application_guarded() {
  printf 'CI application: command='
  if [ "${TURBO_FORCE-}" = true ]; then printf 'TURBO_FORCE=true '; fi
  printf '%q ' "$@"
  printf '\n'
  run_application_guarded "$@"
}

run_ci_application_lane() {
  local lane="$1" aggregate=0
  if [ "$REPOSITORY_SELECTED" = repository=1 ] || has_profile shared-v1; then aggregate=1; fi
  if [ "$lane" = backend ]; then
    if [ "$BREADTH" = aggregate ]; then
      install_once
      run_ci_application_guarded pnpm run be:check
    else
      printf 'CI backend: command=./backend/gradlew -p backend test'
      local selector
      while IFS= read -r selector; do [ -z "$selector" ] || printf ' --tests %s' "$selector"; done <"$TMP_DIR/backend-selectors"
      printf ' --console=plain\n'
      run_backend_focused
    fi
    return
  fi
  install_once
  case "$lane" in
    shared)
      if [ "$aggregate" -eq 1 ]; then
        TURBO_FORCE=true run_ci_application_guarded pnpm --filter @pinpop/design-system run typecheck
        TURBO_FORCE=true run_ci_application_guarded pnpm --filter @pinpop/design-system run test
        TURBO_FORCE=true run_ci_application_guarded pnpm --filter @pinpop/shared run typecheck
        TURBO_FORCE=true run_ci_application_guarded pnpm run map:shared:test
      else
        run_ci_application_guarded pnpm --dir frontend/apps/web exec tsc --noEmit -p ../../packages/shared/tsconfig.json
        run_ci_application_guarded pnpm run map:shared:test
      fi
      if [ "$SHARED_EXPORTS" = exports=1 ]; then
        run_ci_application_guarded node scripts/harness/select-shared-checks.mjs validate-exports
      fi
      ;;
    web)
      if [ "$aggregate" -eq 1 ]; then
        TURBO_FORCE=true run_ci_application_guarded pnpm run web:lint
        TURBO_FORCE=true run_ci_application_guarded pnpm run web:typecheck
        TURBO_FORCE=true run_ci_application_guarded pnpm run web:build
        TURBO_FORCE=true run_ci_application_guarded pnpm run map:web:test
      else
        if has_profile web-v1; then run_ci_application_guarded pnpm run web:lint; fi
        if [ "$SHARED_EXPORTS" = exports=1 ]; then
          TURBO_FORCE=true run_ci_application_guarded pnpm run web:typecheck
        else
          run_ci_application_guarded pnpm run web:typecheck
        fi
        if has_profile web-v1; then
          run_ci_application_guarded pnpm run web:build
          run_ci_application_guarded pnpm run map:web:test
        fi
      fi
      ;;
    native)
      if [ "$aggregate" -eq 1 ]; then
        TURBO_FORCE=true run_ci_application_guarded pnpm run native:typecheck
        TURBO_FORCE=true run_ci_application_guarded pnpm run map:native:test
      else
        if [ "$SHARED_EXPORTS" = exports=1 ]; then
          TURBO_FORCE=true run_ci_application_guarded pnpm run native:typecheck
        else
          run_ci_application_guarded pnpm run native:typecheck
        fi
        if has_profile native-v1; then run_ci_application_guarded pnpm run map:native:test; fi
      fi
      ;;
    *) echo 'error: unknown application lane' >&2; return 1 ;;
  esac
}
