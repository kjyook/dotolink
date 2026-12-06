#!/usr/bin/env bash

prepare_public_fixture() {
  local root="$1" path
  init_repo "$root"
  for path in package.json AGENTS.md CLAUDE.md .codex/config.toml .codex/agents .agents/skills \
    .claude/settings.json .claude/rules .claude/agents .claude/skills docs/harness/sdd.md docs/harness/roles; do
    mkdir -p "$root/$(dirname "$path")"
    cp -R "$ROOT_DIR/$path" "$root/$path"
  done
  commit_all "$root" "seed public interface controls"
}

run_public_parity() {
  PINPOP_ROOT_DIR="$1" PINPOP_BASE_REF="$2" \
  PINPOP_COMMITTED_DATASET= PINPOP_STAGED_DATASET= \
  PINPOP_UNSTAGED_DATASET= PINPOP_UNTRACKED_DATASET= \
    bash "$ROOT_DIR/scripts/harness/check-agent-parity.sh"
}

PACKAGE_SHADOW_ROOT="$TMP_DIR/public-package-shadow"
prepare_public_fixture "$PACKAGE_SHADOW_ROOT"
PACKAGE_SHADOW_BASE="$(git -C "$PACKAGE_SHADOW_ROOT" rev-parse HEAD)"
expect_pass "canonical public controls pass the fresh parity gate" \
  run_public_parity "$PACKAGE_SHADOW_ROOT" "$PACKAGE_SHADOW_BASE"
node - "$PACKAGE_SHADOW_ROOT/package.json" <<'JS'
const fs = require('fs'), path = process.argv[2], value = JSON.parse(fs.readFileSync(path));
value.description = 'Unrelated package metadata may change';
fs.writeFileSync(path, JSON.stringify(value, null, 2) + '\n');
JS
expect_pass "package fields outside harness scripts are not frozen by old Work scope" \
  run_public_parity "$PACKAGE_SHADOW_ROOT" "$PACKAGE_SHADOW_BASE"
node - "$PACKAGE_SHADOW_ROOT/package.json" <<'JS'
const fs = require('fs');
const path = process.argv[2];
const value = JSON.parse(fs.readFileSync(path, 'utf8'));
value.scripts['harness:agents'] = 'node malformed-agent-command.mjs';
fs.writeFileSync(path, `${JSON.stringify(value, null, 2)}\n`);
JS
git -C "$PACKAGE_SHADOW_ROOT" add package.json
git -C "$PACKAGE_SHADOW_ROOT" show "$PACKAGE_SHADOW_BASE:package.json" >"$PACKAGE_SHADOW_ROOT/package.json"
expect_fail "staged malformed package interface cannot hide behind valid worktree bytes" \
  "index root package harness scripts do not match" \
  run_public_parity "$PACKAGE_SHADOW_ROOT" "$PACKAGE_SHADOW_BASE"
git -C "$PACKAGE_SHADOW_ROOT" commit -qm "commit malformed compatibility alias"
git -C "$PACKAGE_SHADOW_ROOT" show "$PACKAGE_SHADOW_BASE:package.json" \
  >"$PACKAGE_SHADOW_ROOT/package.json"
git -C "$PACKAGE_SHADOW_ROOT" add package.json
expect_fail "committed malformed package interface cannot hide behind staged valid bytes" \
  "HEAD root package harness scripts do not match" \
  run_public_parity "$PACKAGE_SHADOW_ROOT" "$PACKAGE_SHADOW_BASE"

PACKAGE_SYMLINK_ROOT="$TMP_DIR/public-package-symlink"
prepare_public_fixture "$PACKAGE_SYMLINK_ROOT"
PACKAGE_SYMLINK_BASE="$(git -C "$PACKAGE_SYMLINK_ROOT" rev-parse HEAD)"
PACKAGE_EXTERNAL="$TMP_DIR/external-valid-package.json"
cp "$PACKAGE_SYMLINK_ROOT/package.json" "$PACKAGE_EXTERNAL"
rm "$PACKAGE_SYMLINK_ROOT/package.json"
ln -s "$PACKAGE_EXTERNAL" "$PACKAGE_SYMLINK_ROOT/package.json"
expect_fail "worktree package symlink cannot redirect semantic validation outside the candidate" \
  "worktree root package must be a non-executable regular file" \
  run_public_parity "$PACKAGE_SYMLINK_ROOT" "$PACKAGE_SYMLINK_BASE"

PARITY_SHADOW_ROOT="$TMP_DIR/public-parity-shadow"
prepare_public_fixture "$PARITY_SHADOW_ROOT"
PARITY_SHADOW_BASE="$(git -C "$PARITY_SHADOW_ROOT" rev-parse HEAD)"
PARITY_SYMLINK_ROOT="$TMP_DIR/public-parity-symlink"
git clone -q --shared "$PARITY_SHADOW_ROOT" "$PARITY_SYMLINK_ROOT"
configure_fixture_git_identity "$PARITY_SYMLINK_ROOT"
PARITY_SYMLINK_BASE="$(git -C "$PARITY_SYMLINK_ROOT" rev-parse HEAD)"
PARITY_EXTERNAL_SDD="$TMP_DIR/external-valid-sdd.md"
cp "$PARITY_SYMLINK_ROOT/docs/harness/sdd.md" "$PARITY_EXTERNAL_SDD"
rm "$PARITY_SYMLINK_ROOT/docs/harness/sdd.md"
ln -s "$PARITY_EXTERNAL_SDD" "$PARITY_SYMLINK_ROOT/docs/harness/sdd.md"
PARITY_SHADOW_PATH=".agents/skills/verify-from-spec/SKILL.md"
node - "$PARITY_SHADOW_ROOT/$PARITY_SHADOW_PATH" <<'JS'
const fs = require('fs');
const path = process.argv[2];
const source = fs.readFileSync(path, 'utf8');
if (!source.includes('Validation authority: current-diff-v2')) process.exit(1);
fs.writeFileSync(path, source.replace('Validation authority: current-diff-v2', 'Validation authority: malformed'));
JS
git -C "$PARITY_SHADOW_ROOT" add "$PARITY_SHADOW_PATH"
git -C "$PARITY_SHADOW_ROOT" commit -qm "commit malformed parity control"
git -C "$PARITY_SHADOW_ROOT" show "$PARITY_SHADOW_BASE:$PARITY_SHADOW_PATH" \
  >"$PARITY_SHADOW_ROOT/$PARITY_SHADOW_PATH"
git -C "$PARITY_SHADOW_ROOT" add "$PARITY_SHADOW_PATH"
run_parity_shadow() {
  PINPOP_ROOT_DIR="$PARITY_SHADOW_ROOT" PINPOP_BASE_REF="$PARITY_SHADOW_BASE" \
  PINPOP_COMMITTED_DATASET= PINPOP_STAGED_DATASET= \
  PINPOP_UNSTAGED_DATASET= PINPOP_UNTRACKED_DATASET= \
    bash "$ROOT_DIR/scripts/harness/check-agent-parity.sh"
}
expect_fail "committed malformed parity control cannot hide behind staged valid bytes" \
  "committed parity control must match" run_parity_shadow
run_parity_symlink() {
  PINPOP_ROOT_DIR="$PARITY_SYMLINK_ROOT" PINPOP_BASE_REF="$PARITY_SYMLINK_BASE" \
  PINPOP_COMMITTED_DATASET= PINPOP_STAGED_DATASET= \
  PINPOP_UNSTAGED_DATASET= PINPOP_UNTRACKED_DATASET= \
    bash "$ROOT_DIR/scripts/harness/check-agent-parity.sh"
}
expect_fail "parity control symlink cannot redirect validation outside the candidate" \
  "parity controls must be non-executable regular files inside the worktree" \
  run_parity_symlink

for wrapper in harness-quick.sh harness-scoped.sh harness-full.sh pre-pr-check.sh; do
  expect_pass "$wrapper has valid shell syntax" bash -n "$ROOT_DIR/scripts/harness/$wrapper"
  expect_exit "$wrapper rejects positional arguments with exit 2" 2 \
    bash "$ROOT_DIR/scripts/harness/$wrapper" unexpected
done

expect_exit "internal dispatcher rejects a missing mode with exit 2" 2 \
  bash "$ROOT_DIR/scripts/harness/current-diff-dispatch.sh"

prepare_policy_routing_fixture() {
  POLICY_FIXTURE="$TMP_DIR/policy-routing-$passed"
  POLICY_LOG="$TMP_DIR/policy-routing-$passed.log"
  mkdir -p "$POLICY_FIXTURE/scripts/harness/tests"
  cp "$ROOT_DIR/scripts/harness/tests/run.sh" "$ROOT_DIR/scripts/harness/tests/lib.sh" "$POLICY_FIXTURE/scripts/harness/tests/"
  cp "$ROOT_DIR/scripts/harness/select-policy-checks.mjs" "$ROOT_DIR/scripts/harness/select-shared-checks.mjs" "$ROOT_DIR/scripts/harness/select-infra-checks.mjs" "$ROOT_DIR/scripts/harness/workflow-scheduling-impact.mjs" "$POLICY_FIXTURE/scripts/harness/"
  : >"$POLICY_LOG"
  local group
  for group in "${full_groups[@]}"; do
    printf 'printf "%%s\\n" "%s" >>"$POLICY_SENTINEL_LOG"\n[ "${POLICY_SENTINEL_FAIL:-}" != "%s" ] || return 7\n' \
      "$group" "$group" >"$POLICY_FIXTURE/scripts/harness/tests/$group.sh"
  done
}

run_nested_focused_selection() {
  local expected_groups="$1"
  shift
  local dataset="$TMP_DIR/focused-selection.nul" output="$TMP_DIR/focused-selection.out"
  prepare_policy_routing_fixture
  write_nul "$dataset" "$@"
  POLICY_SENTINEL_LOG="$POLICY_LOG" PINPOP_ROOT_DIR="$POLICY_FIXTURE" \
    bash "$POLICY_FIXTURE/scripts/harness/tests/run.sh" focused "$dataset" >"$output" 2>"$output.err" || return 1
  [ ! -s "$output.err" ] || { cat "$output.err" >&2; return 1; }
  grep -Fxq "harness policy tests passed (0 cases; groups: $expected_groups)" "$output" || return 1
  node - "$POLICY_LOG" "$expected_groups" <<'JS'
const fs = require('fs');
const expected = process.argv[3] ? process.argv[3].split(' ') : [];
const actual = fs.readFileSync(process.argv[2], 'utf8').split('\n').filter(Boolean);
if (JSON.stringify(actual) !== JSON.stringify(expected)) { console.error({expected, actual}); process.exit(1); }
JS
}

expect_pass "focused runner selects the Backend selection policy group" \
  run_nested_focused_selection backend-selection scripts/harness/tests/backend-selection.sh
expect_pass "focused runner routes the Backend selector dependencies in canonical order" \
  run_nested_focused_selection 'classifier backend-selection spec-selection dispatcher' \
    scripts/harness/select-backend-checks.mjs scripts/harness/tests/classifier.sh
expect_pass "focused runner executes no group for an empty dataset" run_nested_focused_selection ''
expect_pass "focused runner executes no group for known documentation" \
  run_nested_focused_selection '' docs/architecture/current-state.md docs/decisions/0022-harness-policy-fixture-selection.md
expect_pass "focused runner executes no group for the seven async extraction documents" \
  run_nested_focused_selection '' \
    docs/benchmarks/async-extraction-capacity/baseline.md \
    docs/benchmarks/async-extraction-capacity/comparison.md \
    docs/benchmarks/async-extraction-capacity/decision.md \
    docs/benchmarks/async-extraction-capacity/live-baseline.md \
    docs/benchmarks/async-extraction-capacity/live-comparison.md \
    docs/benchmarks/async-extraction-capacity/protocol.md \
    docs/runbooks/async-extraction-capacity.md
expect_fail "unknown control mixed with known docs requires registration" "" \
  run_nested_focused_selection "${full_groups[*]}" docs/architecture/current-state.md scripts/harness/unregistered.mjs

run_policy_routing_modes() {
  prepare_policy_routing_fixture
  POLICY_SENTINEL_LOG="$POLICY_LOG" PINPOP_ROOT_DIR="$POLICY_FIXTURE" \
    bash "$POLICY_FIXTURE/scripts/harness/tests/run.sh" full >/dev/null || return 1
  assert_count "${#full_groups[@]}" . "$POLICY_LOG" || return 1
  local group
  for group in "${full_groups[@]}"; do assert_count 1 "^$group$" "$POLICY_LOG" || return 1; done
  : >"$POLICY_LOG"
  POLICY_SENTINEL_LOG="$POLICY_LOG" PINPOP_ROOT_DIR="$POLICY_FIXTURE" \
    bash "$POLICY_FIXTURE/scripts/harness/tests/run.sh" classifier classifier dispatcher >/dev/null || return 1
  assert_count 2 . "$POLICY_LOG" || return 1
  assert_ordered_lines "$POLICY_LOG" classifier dispatcher || return 1
  : >"$POLICY_LOG"
  POLICY_SENTINEL_LOG="$POLICY_LOG" PINPOP_ROOT_DIR="$POLICY_FIXTURE" \
    bash "$POLICY_FIXTURE/scripts/harness/tests/run.sh" >/dev/null || return 1
  assert_count 4 . "$POLICY_LOG" || return 1
  assert_ordered_lines "$POLICY_LOG" "${core_groups[@]}" || return 1
  : >"$POLICY_LOG"
  local status=0
  POLICY_SENTINEL_FAIL=classifier POLICY_SENTINEL_LOG="$POLICY_LOG" PINPOP_ROOT_DIR="$POLICY_FIXTURE" \
    bash "$POLICY_FIXTURE/scripts/harness/tests/run.sh" full >/dev/null 2>&1 || status=$?
  [ "$status" -eq 7 ] && assert_count 1 '^classifier$' "$POLICY_LOG" && assert_count 1 . "$POLICY_LOG"
}
expect_pass "actual runner preserves core full dedupe order and fail-fast without nested real suites" run_policy_routing_modes
expect_exit "explicit empty group is an invalid invocation" 2 bash "$ROOT_DIR/scripts/harness/tests/run.sh" ''

write_raw_focused_dataset() {
  local output="$1" hex="$2"
  node - "$output" "$hex" <<'JS'
const fs = require('fs');
fs.writeFileSync(process.argv[2], Buffer.from(process.argv[3], 'hex'));
JS
}

run_malformed_focused_dataset() {
  bash "$ROOT_DIR/scripts/harness/tests/run.sh" focused "$1"
}

write_raw_focused_dataset "$TMP_DIR/focused-unterminated.nul" 61
expect_exit "focused runner rejects an unterminated path dataset" 1 \
  run_malformed_focused_dataset "$TMP_DIR/focused-unterminated.nul"
write_raw_focused_dataset "$TMP_DIR/focused-empty-record.nul" 610000
expect_exit "focused runner rejects an empty path record" 1 \
  run_malformed_focused_dataset "$TMP_DIR/focused-empty-record.nul"
write_nul "$TMP_DIR/focused-duplicate.nul" a a
expect_exit "focused runner rejects duplicate paths" 1 \
  run_malformed_focused_dataset "$TMP_DIR/focused-duplicate.nul"
write_nul "$TMP_DIR/focused-unsorted.nul" z a
expect_exit "focused runner rejects unsorted paths" 1 \
  run_malformed_focused_dataset "$TMP_DIR/focused-unsorted.nul"
write_raw_focused_dataset "$TMP_DIR/focused-invalid-utf8.nul" ff00
expect_exit "focused runner rejects invalid UTF-8 paths" 1 \
  run_malformed_focused_dataset "$TMP_DIR/focused-invalid-utf8.nul"

expect_pass "spec parser changes select schema lifecycle, pilot execution and dispatcher policy without rerunning unrelated groups" \
  run_nested_focused_selection 'spec-selection lifecycle-v2 artifact-validation execution-v2 dispatcher' scripts/harness/spec-validation-contract.mjs


run_policy_contract_matrix() {
  node --input-type=module - "$ROOT_DIR" "$TMP_DIR/policy-contract.nul" <<'JS'
import assert from 'node:assert/strict';
import { writeFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
const [root, dataset] = process.argv.slice(2);
const { POLICY_GROUPS, selectPolicy, readPolicyPaths, policyArguments } = await import(pathToFileURL(root + '/scripts/harness/select-policy-checks.mjs'));
const all = 'classifier backend-selection shared-selection spec-selection current-content legacy-compatibility secret-scanning lifecycle-v2 artifact-validation execution-v2 public-interface dispatcher'.split(' ');
assert.deepEqual(POLICY_GROUPS, all);
let checks = 0;
const canonical = (paths) => [...new Set(paths)].sort((a, b) => Buffer.compare(Buffer.from(a), Buffer.from(b)));
function expect(paths, groups, options) {
  assert.deepEqual(selectPolicy(canonical(paths), options), { kind: groups.length === 12 ? 'full' : groups.length ? 'groups' : 'none', groups }, paths.join(', ')); checks++;
}
// Approved finite dependency contract, including every exact control entry.
for (const [files, groups] of [
  ['policy-reuse.mjs document-impact.mjs validate-documents.mjs select-policy-checks.mjs tests/run.sh tests/lib.sh test-policy.sh current-diff-dispatch.sh prepare-current-plan.sh ci-bootstrap.sh execute-current-plan.sh ci-plan.sh ci-run-lane.sh ci-lanes.mjs ci-reuse.sh ci-application-reuse.mjs ci-application-inputs.mjs candidate-identity.mjs select-quick-checks.mjs validate-classifier-output.mjs classify-bootstrap-base.sh validate-branch-topology.sh pre-pr-check.sh harness-quick.sh harness-scoped.sh harness-full.sh', all],
  ['tests/ci-lanes.sh', ['dispatcher']],
  ['post-merge-validation.mjs tests/post-merge-validation.sh', ['spec-selection', 'public-interface', 'dispatcher']],
  ['classify-changes.sh select-shared-checks.mjs', ['classifier', 'shared-selection', 'spec-selection', 'lifecycle-v2', 'dispatcher']],
  ['workflow-scheduling-impact.mjs select-infra-checks.mjs', ['classifier', 'spec-selection', 'public-interface', 'dispatcher']],
  ['run-infra-check.mjs', ['spec-selection', 'public-interface', 'dispatcher']],
  ['select-workspace-checks.mjs', ['classifier', 'shared-selection', 'spec-selection', 'public-interface', 'dispatcher']],
  ['select-backend-checks.mjs', ['backend-selection', 'spec-selection', 'dispatcher']],
  ['spec-validation-contract.mjs', ['spec-selection', 'lifecycle-v2', 'artifact-validation', 'execution-v2', 'dispatcher']],
  ['validate-specs.sh validate-work-items.sh validate-work-items.mjs', ['spec-selection', 'lifecycle-v2', 'artifact-validation', 'dispatcher']],
  ['select-spec-checks.mjs validate-pr-lifecycle.sh validate-pr-lifecycle.mjs', ['spec-selection', 'lifecycle-v2', 'dispatcher']],
  ['legacy-compatibility.mjs', ['spec-selection', 'legacy-compatibility', 'lifecycle-v2', 'artifact-validation', 'dispatcher']],
  ['validate-executions.sh', ['spec-selection', 'lifecycle-v2', 'execution-v2', 'dispatcher']],
  ['validate-current-content.mjs', ['shared-selection', 'spec-selection', 'current-content', 'dispatcher']],
  ['check-secrets.sh secret-scan.mjs', ['spec-selection', 'secret-scanning', 'dispatcher']],
  ['check-agent-parity.sh', ['spec-selection', 'public-interface', 'dispatcher']],
]) for (const file of files.split(' ')) expect(['scripts/harness/' + file], groups);
expect(['.env.local.example'], ['spec-selection','public-interface']);
for (const suffix of ['/child', '.bak']) assert.throws(() => selectPolicy(['.env.local.example'+suffix]), /mapping required/);
for (const group of all) expect([`scripts/harness/tests/${group}.sh`], [group]);
for (const path of ['infra/gocd/contracts/activation.schema.json', 'infra/gocd/control/policy.mjs', 'infra/gocd/control/tests/policy.test.mjs', 'infra/gocd/control/tools.mjs', 'infra/gocd/control/tests/tools.test.mjs']) {
  expect([path], ['spec-selection','public-interface','dispatcher']);
  expect([path], all, {forceFull:true});
}
for (const path of ['infra/gocd/control/unknown.mjs','infra/gocd/control/state.mjs','infra/gocd/contracts/activation.schema.json/child']) {
  for (const options of [{},{forceFull:true}]) assert.throws(()=>selectPolicy([path],options),/mapping required/);
}
const {CI_RUNNER_ISOLATION_PATHS, infraContribution} = await import(process.argv[2]+'/scripts/harness/select-infra-checks.mjs');
for (const path of CI_RUNNER_ISOLATION_PATHS) {
  const contribution = infraContribution(path, [['before','after']], snapshot => snapshot==='before' ? {type:'missing'} : {type:'regular',mode:'100755',text:'fixture'});
  assert.deepEqual(contribution.infra, ['ci-runner-isolation']);
  expect([path], []);
  expect([path], ['spec-selection','public-interface','dispatcher'], {contributions:{[path]:contribution.policy}});
  expect([path], all, {forceFull:true});
}
for (const path of ['scripts/infra/aws-ci/unknown.sh', 'scripts/infra/aws-ci/terraform-isolated-check.sh/child']) {
  for (const options of [{},{forceFull:true}]) assert.throws(()=>selectPolicy([path],options),/mapping required/);
}
const gocdControl = [
  ...['backend.tf','versions.tf','providers.tf','main.tf','variables.tf','outputs.tf','.terraform.lock.hcl','tests/mock.tftest.hcl','README.md'].map(p=>`infra/terraform/ci/gocd/${p}`),
  ...['compose.yml','cruise-config.xml','toolchain.lock.json','bootstrap.mjs','pinpop-gocd.service','public-viewer.mjs','tests/foundation.test.mjs'].map(p=>`infra/gocd/server/${p}`),
  'infra/gocd/agents/Dockerfile','infra/gocd/agents/sandbox-policy.json',
];
for (const path of gocdControl) {
  expect([path], ['spec-selection','public-interface','dispatcher']);
  expect([path], all, {forceFull:true});
}
for (const path of ['infra/gocd/server/unknown.mjs','infra/gocd/agents/Dockerfile/child','infra/terraform/ci/gocd/extra.tf']) {
  for (const options of [{},{forceFull:true}]) assert.throws(()=>selectPolicy([path],options),/mapping required/);
}
const { GOCD_CI_AGENT_PATHS, GOCD_CI_PIPELINE_PATHS, GOCD_CI_COMPATIBILITY_INPUTS, GOCD_INTAKE_PATHS, GOCD_PACKAGE_PATHS, GOCD_DEV_PATHS, GOCD_OPS_PATHS, GOCD_WORKFLOW_PATHS } = await import(process.argv[2]+'/scripts/harness/select-infra-checks.mjs');
for(const path of ['infra/gocd/ci/agent/capacity-host.mjs','infra/gocd/ci/runtime/capacity.mjs','infra/gocd/ci/tests/capacity.test.mjs']) expect([path], ['spec-selection','public-interface','dispatcher']);
for(const path of [...GOCD_CI_AGENT_PATHS,...GOCD_CI_PIPELINE_PATHS,...GOCD_CI_COMPATIBILITY_INPUTS,...GOCD_INTAKE_PATHS,...GOCD_PACKAGE_PATHS,...GOCD_DEV_PATHS,...GOCD_OPS_PATHS,...GOCD_WORKFLOW_PATHS]) {
  expect([path], path === '.github/workflows/harness-check.yml' ? all : ['spec-selection','public-interface','dispatcher']);
  expect([path], all, {forceFull:true});
}
for(const path of ['infra/gocd/ci/integration/unknown.mjs','infra/gocd/ci/agent/unknown.mjs','infra/terraform/ci/gocd-ci/extra.tf','infra/gocd/ci/agent/job.mjs/child','infra/gocd/intake/unknown.mjs','infra/gocd/github/unknown.json','infra/gocd/build/unknown.mjs','infra/gocd/build/package.mjs/child','infra/gocd/operations/unknown.mjs','infra/gocd/operations/ops.mjs/child']) {
  for(const options of [{},{forceFull:true}]) assert.throws(()=>selectPolicy([path],options),/mapping required/);
}
for (const path of ['docs/harness/sdd.md', '.gitignore']) expect([path], all);
for (const kind of ['spec', 'work-item', 'review']) expect([`docs/specs/templates/${kind}.template.md`], ['artifact-validation']);
for (const domain of ['README', 'input-sources', 'source-acquisition', 'ai-extraction', 'place-event-data', 'information-card', 'execution-visit', 'sharing-social', 'map-location', 'auth-identity', 'ops-observability']) expect([`docs/rules/domains/${domain}.md`], ['artifact-validation']);
for (const path of ['docs/executions/README.md', 'docs/executions/execution.template.md']) expect([path], ['execution-v2']);
const adapters = ['AGENTS.md', 'CLAUDE.md', '.codex/config.toml', '.claude/settings.json'];
for (const role of ['planner', 'reviewer', 'verifier']) adapters.push(`docs/harness/roles/${role}.md`, `.codex/agents/pinpop-${role}.toml`, `.claude/agents/pinpop-${role}.md`);
for (const skill of ['plan-feature', 'implement-from-spec', 'verify-from-spec', 'review-from-spec', 'pre-pr-check']) adapters.push(`.agents/skills/${skill}/SKILL.md`, `.agents/skills/${skill}/agents/openai.yaml`, `.claude/skills/${skill}/SKILL.md`);
for (const rule of ['backend', 'infra', 'native', 'sdd', 'shared', 'specs', 'web']) adapters.push(`.claude/rules/${rule}.md`);
for (const path of adapters) expect([path], ['public-interface']);
const none = ['README.md', 'LICENSE', 'LICENSE.MIT', 'CHANGELOG.md', 'docs/specs/README.md', 'docs/decisions/README.md', 'docs/decisions/0022-valid.md', 'docs/architecture/current-state.md', 'docs/architecture/proposals/future/note.md', 'docs/rules/product-principles.md', '.github/pull_request_template.md', 'docs/specs/features/demo/spec.md', 'docs/specs/features/demo/review.md', 'docs/specs/features/demo/work-items/one.md', 'docs/executions/demo/run-one.md', 'backend/src/main/java/com/pinpop/Input.java', 'frontend/apps/web/src/page.tsx', 'frontend/apps/native/src/App.tsx', 'frontend/packages/shared/src/a.ts', 'frontend/packages/design-system/src/a.ts', 'scripts/run-place-enrichment-search-llm-evaluation.sh'];
for (const surface of ['backend', 'web', 'native', 'shared', 'infra']) none.push(`docs/rules/surfaces/${surface}.md`);
none.push('docs/runbooks/kakao-auth-session-operations.md');
none.push('docs/runbooks/gocd-ci.md');
none.push('docs/runbooks/production-monitoring-readiness.md');
const appleAuthInputs = [
  'contracts/auth/v1/README.md',
  'contracts/auth/v1/account-deletion-provider-action-required.json',
  'contracts/auth/v1/apple-bootstrap-disabled.json',
  'contracts/auth/v1/apple-login-attempt-created.json',
  'contracts/auth/v1/apple-login-attempt-request.json',
  'contracts/auth/v1/apple-login-complete-request.json',
  'contracts/auth/v1/apple-login-completed-membership.json',
  'contracts/auth/v1/apple-login-completed-signup.json',
  'contracts/auth/v1/authenticated-account-apple.json',
  'contracts/auth/v1/problem-apple-credential-invalid.json',
  'scripts/auth/verify.sh', 'scripts/auth/verify-static-contracts.sh',
];
none.push(...appleAuthInputs);
const kakaoNativeAuthInputs = [
  'contracts/auth/v1/kakao-native-attempt-created.json',
  'contracts/auth/v1/kakao-native-attempt-request.json',
  'contracts/auth/v1/kakao-native-capabilities.json',
  'contracts/auth/v1/kakao-native-complete-request.json',
  'contracts/auth/v1/kakao-native-completed-member.json',
  'contracts/auth/v1/kakao-native-completed-signup.json',
  'contracts/auth/v1/problem-kakao-credential-invalid.json',
];
none.push(...kakaoNativeAuthInputs);
for (const path of [...kakaoNativeAuthInputs.map(path => `${path}/child`),
  'contracts/auth/v1/kakao-native-unregistered.json', 'contracts/auth/v2/kakao-native-capabilities.json']) {
  assert.throws(() => selectPolicy([path]), /mapping required/);
  assert.throws(() => selectPolicy(canonical(['README.md', path, 'scripts/harness/tests/classifier.sh']), {forceFull:true}), /mapping required/);
}
for (const path of [...appleAuthInputs.map(path => `${path}/child`),
  'contracts/auth/v1/apple-unregistered.json', 'contracts/auth/v2/apple-bootstrap-disabled.json',
  'scripts/auth/verify-copy.sh', 'scripts/auth/unregistered.sh']) {
  assert.throws(() => selectPolicy([path]), /mapping required/);
  assert.throws(() => selectPolicy(canonical(['README.md', path, 'scripts/harness/tests/classifier.sh']), {forceFull:true}), /mapping required/);
}
for (const path of none) { expect([path], []); expect([path], all, { forceFull: true }); }
for (const path of [
  ...['baseline', 'live-baseline', 'protocol', 'comparison', 'live-comparison', 'decision']
    .map(name => `docs/benchmarks/async-extraction-capacity/${name}.md`),
  'docs/runbooks/async-extraction-capacity.md',
]) expect([path], []);
for (const path of ['docs/benchmarks/async-extraction-capacity/notes.md',
  'docs/benchmarks/async-extraction-capacity/nested/baseline.md',
  'docs/runbooks/async-extraction-capacity-extra.md']) {
  for (const options of [{}, { forceFull: true }]) assert.throws(() => selectPolicy([path], options), /mapping required/);
}
for (const root of ['backend/', 'frontend/apps/web/', 'frontend/apps/native/', 'frontend/packages/shared/', 'frontend/packages/design-system/']) {
  for (const name of ['nested/package.json', 'nested/pnpm-lock.yaml', 'nested/package-lock.json', 'nested/yarn.lock']) {
    for (const options of [{}, {forceFull:true}]) assert.throws(() => selectPolicy([root + name], options), /mapping required/);
  }
}
for (const path of ['pnpm-lock.yaml', 'pnpm-workspace.yaml', 'turbo.json', 'frontend/apps/web/package.json', 'frontend/apps/native/package.json', 'frontend/apps/native/modules/pinpop-kakao-map/package.json', 'frontend/apps/native/modules/pinpop-naver-map/package.json', 'frontend/apps/native/modules/pinpop-walking-route-permission/package.json', 'frontend/packages/shared/package.json', 'frontend/packages/design-system/package.json']) expect([path], []);
for (const path of ['infra/aws-dev/runtime/bin/deploy-runtime', 'infra/aws-dev/runtime/bin/prepare-tls',
  'infra/aws-dev/static-web-edge/functions.mjs', 'infra/aws-dev/static-web-edge/publication.mjs',
  'infra/terraform/envs/dev/web-edge/README.md', 'infra/terraform/envs/dev/api-origin-certificate/main.tf']) expect([path], []);
for (const path of ['infra/aws-dev/runtime/bin/unregistered', 'infra/aws-dev/static-web-edge/unregistered.mjs',
  'infra/terraform/envs/dev/api-origin-certificate/unregistered.tf', '.github/workflows/terraform-check.yml']) {
  assert.throws(() => selectPolicy([path]), /mapping required/);
}
expect(['docs/runbooks/naver-place-transition.md'], []);
for(const path of ['docs/runbooks/naver-place-transition-copy.md','docs/runbooks/naver-place-transition.md/child']) assert.throws(()=>selectPolicy([path]),/mapping required/);
expect(['package.json'], ['shared-selection', 'spec-selection', 'public-interface', 'dispatcher']);
expect(['.nvmrc'], all);
expect([], []); expect([], all, { forceFull: true });
for (const path of ['docs/runbooks/kakao-auth-session-operations-copy.md', 'docs/runbooks/kakao-auth-session-operations.md/child',
  'docs/runbooks/production-monitoring-readiness-copy.md', 'docs/runbooks/production-monitoring-readiness.md/child']) {
  assert.throws(() => selectPolicy([path]), /mapping required/);
  assert.throws(() => selectPolicy(canonical(['README.md', path, 'scripts/harness/tests/classifier.sh']), {forceFull:true}), /mapping required/);
}
for (const path of ['backend/scripts/migrate-data.sh', 'frontend/apps/web/infra/package.json', 'frontend/apps/native/modules/pinpop-walking-route-permission-copy/package.json', 'frontend/packages/new/src/a.ts', 'frontend/packages/new/package.json', 'scripts/harness/shared-runtime-probe.sh', 'scripts/harness/tests/new.sh', 'scripts/harness/unknown.mjs', 'scripts/run-place-enrichment-search-llm-evaluation-copy.sh', 'docs/rules/domains/new-domain.md', 'docs/specs/templates/new.template.md', 'docs/executions/demo/Bad_ID.md', 'docs/specs/features/demo/work-items/Bad_ID.md', '.agents/skills/new/SKILL.md', '.codex/agents/new.toml', 'docs/decisions/invalid.md', 'README.md.bak', 'LICENSE.fixture/child.md', 'readme.md', '\uFEFFREADME.md', 'AGENTS.md/child', 'unknown']) {
  assert.throws(() => selectPolicy([path]), /mapping required/);
  assert.throws(() => selectPolicy(canonical(['README.md', path, 'scripts/harness/tests/classifier.sh']), {forceFull:true}), /mapping required/);
}
expect(['scripts/harness/check-agent-parity.sh', 'scripts/harness/spec-validation-contract.mjs'], ['spec-selection', 'lifecycle-v2', 'artifact-validation', 'execution-v2', 'public-interface', 'dispatcher']);
for (const path of ['AGENTS.md', 'docs/rules/domains/README.md', 'unknown', 'README.md']) expect([path], [], { quick: true, forceFull: true });
expect(['package.json'], ['shared-selection', 'spec-selection', 'public-interface', 'dispatcher'], {quick:true});
for (const path of ['scripts/harness/unknown.mjs', 'docs/harness/new.md', 'docs/specs/templates/new.md']) assert.throws(() => selectPolicy([path], {quick:true}), /mapping required/);
expect(['AGENTS.md', 'scripts/harness/tests/classifier.sh'], ['classifier', 'public-interface'], { quick: true });
assert.throws(() => selectPolicy(canonical(['unknown', 'scripts/harness/tests/classifier.sh']), {quick:true}), /mapping required/);
for (const raw of ['a', '\0', 'a\0\0', 'a\0a\0', 'z\0a\0', '/absolute\0', '../escape\0', './relative\0', 'a//b\0', 'a/../b\0', Buffer.from([255, 0])]) {
  writeFileSync(dataset, raw); assert.throws(() => readPolicyPaths(dataset)); checks++;
}
writeFileSync(dataset, '\uFEFFREADME.md\0'); assert.deepEqual(readPolicyPaths(dataset), ['\uFEFFREADME.md']); checks++;
for (const plan of [{kind:'none',groups:['classifier']}, {kind:'full',groups:[]}, {kind:'groups',groups:[]}, {kind:'groups',groups:['classifier','classifier']}, {kind:'groups',groups:['dispatcher','classifier']}, {kind:'groups',groups:['unknown']}, {kind:'full',groups:all,skip:true}]) { assert.throws(() => policyArguments(plan)); checks++; }
assert.deepEqual(policyArguments(selectPolicy([])), []);
assert.deepEqual(policyArguments(selectPolicy(['AGENTS.md'])), ['public-interface']);
assert.deepEqual(policyArguments(selectPolicy([], { forceFull: true })), ['full']);
console.log(`policy contract matrix passed (${checks} assertions; synthetic selection only)`);
JS
}
expect_pass "closed policy map overrides quick boundaries strict input and plan validation" run_policy_contract_matrix
