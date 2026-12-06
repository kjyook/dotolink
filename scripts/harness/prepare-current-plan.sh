#!/usr/bin/env bash
# Private sourced preparation shared by the canonical dispatcher and CI hint.
# The caller supplies REQUESTED_MODE and emit_mode; no persisted plan is reused.
[ "${BASH_SOURCE[0]}" != "$0" ] || {
  echo "error: prepare-current-plan.sh must be sourced by a harness entrypoint" >&2
  exit 2
}

HARNESS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
HARNESS_ROOT="$(cd "$HARNESS_DIR/../.." && pwd -P)"
ROOT_DIR="${PINPOP_ROOT_DIR:-$HARNESS_ROOT}"
BASE_INPUT="${PINPOP_BASE_REF:-origin/develop}"
ROOT_DIR="$(cd "$ROOT_DIR" && pwd -P)"
[ "$ROOT_DIR" = "$HARNESS_ROOT" ] || {
  echo "error: PINPOP_ROOT_DIR must identify the worktree containing this harness" >&2
  exit 1
}
cd "$ROOT_DIR"

for git_context in GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE GIT_OBJECT_DIRECTORY GIT_ALTERNATE_OBJECT_DIRECTORIES GIT_COMMON_DIR; do
  if [ -n "${!git_context+x}" ]; then
    echo "error: alternate Git context is not allowed: $git_context" >&2
    exit 1
  fi
done
if ! GIT_TOP="$(git rev-parse --show-toplevel 2>/dev/null)"; then
  echo "error: harness root is not a Git worktree" >&2
  exit 1
fi
GIT_TOP="$(cd "$GIT_TOP" && pwd -P)"
[ "$GIT_TOP" = "$ROOT_DIR" ] || {
  echo "error: harness root must equal the physical Git worktree root" >&2
  exit 1
}
export PINPOP_ROOT_DIR="$ROOT_DIR"
GRAFTS_FILE="$(git rev-parse --git-path info/grafts 2>/dev/null)"
[ ! -s "$GRAFTS_FILE" ] || {
  echo "error: legacy Git grafts are not allowed" >&2
  exit 1
}

for command_name in git node cmp bash pnpm; do
  command -v "$command_name" >/dev/null 2>&1 || {
    echo "error: required command not found: $command_name" >&2
    exit 1
  }
done

if ! TRUSTED_ENDPOINT="$(git rev-parse --verify "$BASE_INPUT^{commit}" 2>/dev/null)"; then
  echo "error: trusted endpoint does not resolve to a commit: $BASE_INPUT" >&2
  exit 1
fi
if ! CANDIDATE_HEAD="$(git rev-parse --verify 'HEAD^{commit}' 2>/dev/null)"; then
  echo "error: HEAD does not resolve to a commit" >&2
  exit 1
fi
# Freeze the observed endpoint while establishing the lifecycle. Non-Closure
# invocations restore the mutable-ref guard before executing their final plan.
IDENTITY_BASE_INPUT="$TRUSTED_ENDPOINT"

PR_BASE_BRANCH="${PINPOP_PR_BASE_BRANCH:-}"
PUSH_BRANCH="${PINPOP_PUSH_BRANCH:-}"
REF_CREATED="${PINPOP_REF_CREATED:-false}"
case "$REF_CREATED" in
  true|false) ;;
  *) echo "error: PINPOP_REF_CREATED must be true or false" >&2; exit 1 ;;
esac

# Internal component selectors are never public dispatcher inputs. Canonical
# invocations bind each one from the frozen candidate below.
unset PINPOP_FEATURE_ROOT PINPOP_DOMAIN_ROOT PINPOP_EXECUTION_ROOT \
  PINPOP_CHANGED_PATHS_DATASET PINPOP_COMMITTED_DATASET \
  PINPOP_STAGED_DATASET PINPOP_UNSTAGED_DATASET PINPOP_UNTRACKED_DATASET \
  PINPOP_SKIP_BASE_REVIEWED PINPOP_SKIP_BASE_TERMINAL \
  PINPOP_ALLOW_PENDING_WORK_REVIEW PINPOP_TRUSTED_ENDPOINT \
  PINPOP_COMPARISON_BASE PINPOP_BOOTSTRAP_STATE PINPOP_TRUSTED_MAIN \
  PINPOP_APPLICATION_BREADTH PINPOP_BACKEND_SELECTORS PINPOP_BACKEND_AUX_SNAPSHOT \
  PINPOP_SPEC_SELECTION_OUTPUT

TRUSTED_MAIN="-"
if [ "$PUSH_BRANCH" = "develop" ] && [ "$REF_CREATED" = "true" ]; then
  if ! TRUSTED_MAIN="$(git rev-parse --verify 'refs/remotes/origin/main^{commit}' 2>/dev/null)"; then
    echo "error: trusted main ref not found: refs/remotes/origin/main" >&2
    exit 1
  fi
fi
if [ -z "$PR_BASE_BRANCH" ] && [ "$REF_CREATED" = "false" ]; then
  case "$PUSH_BRANCH" in
    main|develop)
      git merge-base --is-ancestor "$TRUSTED_ENDPOINT" "$CANDIDATE_HEAD" 2>/dev/null || {
        echo "error: trusted-branch push endpoint must be an ancestor of HEAD" >&2
        exit 1
      }
      ;;
  esac
fi

if ! COMPARISON_BASE="$(git merge-base "$TRUSTED_ENDPOINT" "$CANDIDATE_HEAD" 2>/dev/null)" \
  || [ -z "$COMPARISON_BASE" ]; then
  echo "error: cannot calculate comparison base" >&2
  exit 1
fi

TMP_ROOT="${TMPDIR:-/tmp}"
TMP_DIR="$(mktemp -d "$TMP_ROOT/pinpop-current-diff.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT HUP INT TERM

node "$HARNESS_DIR/candidate-identity.mjs" "$TMP_DIR/identity-before" \
  "$IDENTITY_BASE_INPUT" "$TRUSTED_ENDPOINT" "$CANDIDATE_HEAD" "$TRUSTED_MAIN"

# These are the only four candidate-path enumeration calls in a canonical
# invocation. Every path-driven consumer receives one of these frozen files.
git diff --no-ext-diff --no-textconv --no-renames --name-only -z "$COMPARISON_BASE".."$CANDIDATE_HEAD" -- >"$TMP_DIR/committed.nul" \
  || { echo "error: failed to freeze committed paths" >&2; exit 1; }
git diff --cached --no-ext-diff --no-textconv --no-renames --name-only -z "$CANDIDATE_HEAD" -- >"$TMP_DIR/staged.nul" \
  || { echo "error: failed to freeze staged paths" >&2; exit 1; }
git diff --no-ext-diff --no-textconv --no-renames --name-only -z -- >"$TMP_DIR/unstaged.nul" \
  || { echo "error: failed to freeze unstaged paths" >&2; exit 1; }
git ls-files --others --exclude-standard -z -- >"$TMP_DIR/untracked.nul" \
  || { echo "error: failed to freeze untracked paths" >&2; exit 1; }

node - "$TMP_DIR/paths.nul" \
  "$TMP_DIR/committed.nul" "$TMP_DIR/staged.nul" "$TMP_DIR/unstaged.nul" "$TMP_DIR/untracked.nul" <<'JS'
const fs = require('fs');
const [output, ...inputs] = process.argv.slice(2);
const paths = new Map();
for (const input of inputs) {
  const raw = fs.readFileSync(input);
  if (raw.length === 0) continue;
  if (raw[raw.length - 1] !== 0) {
    console.error(`error: source dataset is not NUL terminated: ${input}`);
    process.exit(1);
  }
  let start = 0;
  for (let index = 0; index < raw.length; index += 1) {
    if (raw[index] !== 0) continue;
    const path = raw.subarray(start, index);
    if (path.length === 0) {
      console.error(`error: source dataset contains an empty path: ${input}`);
      process.exit(1);
    }
    paths.set(path.toString('hex'), Buffer.from(path));
    start = index + 1;
  }
}
const sorted = [...paths.values()].sort(Buffer.compare);
fs.writeFileSync(output, sorted.length ? Buffer.concat(sorted.flatMap((path) => [path, Buffer.from([0])])) : Buffer.alloc(0));
JS

CONTROL_FILES=()
CONTROL_HASHES=()

control_file_hashes() {
  node - "$@" <<'JS'
const { createHash } = require('crypto');
const { readFileSync } = require('fs');
for (const path of process.argv.slice(2)) {
  process.stdout.write(`${createHash('sha256').update(readFileSync(path)).digest('hex')}\n`);
}
JS
}

snapshot_control_files() {
  local source hash_output
  hash_output="$(control_file_hashes "$@")" || return 1
  for source in "$@"; do
    CONTROL_FILES+=("$source")
  done
  while IFS= read -r source; do
    [ -n "$source" ] && CONTROL_HASHES+=("$source")
  done <<<"$hash_output"
  [ "${#CONTROL_FILES[@]}" -eq "${#CONTROL_HASHES[@]}" ] || {
    echo "error: failed to snapshot dispatcher control files" >&2
    return 1
  }
}

current_control_hashes() {
  local hash_output hash
  hash_output="$(control_file_hashes "${CONTROL_FILES[@]}")" || return 1
  CURRENT_CONTROL_HASHES=()
  while IFS= read -r hash; do
    [ -n "$hash" ] && CURRENT_CONTROL_HASHES+=("$hash")
  done <<<"$hash_output"
  [ "${#CURRENT_CONTROL_HASHES[@]}" -eq "${#CONTROL_HASHES[@]}" ] || {
    echo "error: failed to read dispatcher control files" >&2
    return 1
  }
}

assert_control_files() {
  local index
  current_control_hashes || return 1
  for ((index = 0; index < ${#CONTROL_FILES[@]}; index += 1)); do
    [ "${CURRENT_CONTROL_HASHES[$index]}" = "${CONTROL_HASHES[$index]}" ] || {
      echo "error: frozen dispatcher input or output was mutated" >&2
      return 1
    }
  done
}

snapshot_control_files \
  "$TMP_DIR/identity-before" \
  "$TMP_DIR/committed.nul" "$TMP_DIR/staged.nul" \
  "$TMP_DIR/unstaged.nul" "$TMP_DIR/untracked.nul" "$TMP_DIR/paths.nul"

# Only a single feature's artifact delta containing its spec can be a Closure.
# Keep the original early ref guard for every other shape; lifecycle still has
# to prove an actual source-free Closure before its final plan is selected.
CLOSURE_SHAPE="$(node --input-type=module - "$TMP_DIR/paths.nul" "$HARNESS_DIR/document-impact.mjs" <<'JS'
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
const { featureOf, nulPaths } = await import(pathToFileURL(process.argv[3]));
const paths = nulPaths(readFileSync(process.argv[2])), feature = featureOf(paths[0] || '');
process.stdout.write(feature && paths.every(path => featureOf(path) === feature)
  && paths.includes(`docs/specs/features/${feature}/spec.md`) ? 'possible' : 'no');
JS
)"
if [ "$REQUESTED_MODE" = quick ] || [ "$CLOSURE_SHAPE" != possible ]; then
  IDENTITY_BASE_INPUT="$BASE_INPUT"
fi
node "$HARNESS_DIR/candidate-identity.mjs" "$TMP_DIR/identity-after-freeze" \
  "$IDENTITY_BASE_INPUT" "$TRUSTED_ENDPOINT" "$CANDIDATE_HEAD" "$TRUSTED_MAIN"
assert_control_files
cmp -s "$TMP_DIR/identity-before" "$TMP_DIR/identity-after-freeze" || {
  echo "error: Git-visible candidate drifted while datasets were frozen" >&2
  exit 1
}

assert_identity() {
  assert_control_files || return 1
  node "$HARNESS_DIR/candidate-identity.mjs" "$TMP_DIR/identity-current" \
    "$IDENTITY_BASE_INPUT" "$TRUSTED_ENDPOINT" "$CANDIDATE_HEAD" "$TRUSTED_MAIN"
  cmp -s "$TMP_DIR/identity-before" "$TMP_DIR/identity-current" || {
    echo "error: harness command changed the Git-visible candidate" >&2
    return 1
  }
}

run_guarded() {
  "$@" || return $?
  assert_identity
}

run_application_guarded() {
  (
    unset PINPOP_ROOT_DIR
    "$@"
  ) || return $?
  assert_identity
}

run_guarded bash "$HARNESS_DIR/classify-changes.sh" \
  "$TMP_DIR/paths.nul" "$TMP_DIR/provisional-surfaces" "$TMP_DIR/provisional-profiles" \
  "$TMP_DIR/provisional-classified-mode" "$TMP_DIR/provisional-classified-breadth"
snapshot_control_files "$TMP_DIR/provisional-surfaces" "$TMP_DIR/provisional-profiles" \
  "$TMP_DIR/provisional-classified-mode" "$TMP_DIR/provisional-classified-breadth"
run_guarded node "$HARNESS_DIR/validate-classifier-output.mjs" \
  "$TMP_DIR/provisional-surfaces" "$TMP_DIR/provisional-profiles" \
  "$TMP_DIR/provisional-classified-mode" "$TMP_DIR/provisional-classified-breadth"
run_guarded node "$HARNESS_DIR/select-shared-checks.mjs" prepare \
  "$ROOT_DIR" "$COMPARISON_BASE" "$TMP_DIR/paths.nul" \
  "$TMP_DIR/committed.nul" "$TMP_DIR/staged.nul" "$TMP_DIR/unstaged.nul" "$TMP_DIR/untracked.nul" \
  "$TMP_DIR/provisional-surfaces" "$TMP_DIR/provisional-profiles" \
  "$TMP_DIR/provisional-classified-mode" "$TMP_DIR/provisional-classified-breadth" \
  "$TMP_DIR/surfaces" "$TMP_DIR/profiles" "$TMP_DIR/classified-mode" "$TMP_DIR/classified-breadth" \
  "$TMP_DIR/shared-plan"
# Content-based contributions must be final before lifecycle/mode classification.
# Direct quick alone keeps its historical no-trigger boundary.
if [ "$REQUESTED_MODE" != quick ] || node --input-type=module - "$HARNESS_DIR/select-policy-checks.mjs" "$TMP_DIR/paths.nul" <<'JS'
import { pathToFileURL } from 'node:url';
const { readPolicyPaths, quickPolicyTriggered } = await import(pathToFileURL(process.argv[2]));
process.exit(quickPolicyTriggered(readPolicyPaths(process.argv[3])) ? 0 : 1);
JS
then
  run_guarded node "$HARNESS_DIR/select-workspace-checks.mjs" "$ROOT_DIR" "$COMPARISON_BASE" "$TMP_DIR" "$REQUESTED_MODE"
else
  cp "$TMP_DIR/surfaces" "$TMP_DIR/consumer-surfaces"
  printf '%s\n' '{"profiles":[],"backendAggregate":false,"infra":[],"contributions":{},"inputs":[]}' >"$TMP_DIR/impact.json"
fi
snapshot_control_files "$TMP_DIR/surfaces" "$TMP_DIR/profiles" \
  "$TMP_DIR/classified-mode" "$TMP_DIR/classified-breadth" "$TMP_DIR/shared-plan" "$TMP_DIR/impact.json" "$TMP_DIR/consumer-surfaces"
run_guarded node "$HARNESS_DIR/validate-classifier-output.mjs" \
  "$TMP_DIR/consumer-surfaces" "$TMP_DIR/profiles" "$TMP_DIR/classified-mode" "$TMP_DIR/classified-breadth"
run_guarded node - "$TMP_DIR/shared-plan" <<'JS'
const raw = require('fs').readFileSync(process.argv[2], 'utf8');
if (!/^exports=[01]\nsubsumed=[01]\n$/.test(raw)) {
  console.error('error: invalid Shared execution plan');
  process.exit(1);
}
JS
{ IFS= read -r SHARED_EXPORTS; IFS= read -r SHARED_SUBSUMED; } <"$TMP_DIR/shared-plan"
IFS= read -r CLASSIFIED_MODE <"$TMP_DIR/classified-mode"
IFS= read -r CLASSIFIED_BREADTH <"$TMP_DIR/classified-breadth"
case "$REQUESTED_MODE" in
  quick) MODE=quick; BREADTH=none ;;
  scoped)
    if [ "$CLASSIFIED_MODE" = "full" ]; then MODE=full; else MODE=scoped; fi
    BREADTH="$CLASSIFIED_BREADTH"
    ;;
  full) MODE=full; BREADTH=aggregate ;;
  check) MODE="$CLASSIFIED_MODE"; BREADTH="$CLASSIFIED_BREADTH" ;;
esac
printf '%s\n' "$BREADTH" >"$TMP_DIR/selected-breadth"
snapshot_control_files "$TMP_DIR/selected-breadth"
run_guarded node "$HARNESS_DIR/select-backend-checks.mjs" \
  prepare "$ROOT_DIR" "$TMP_DIR/paths.nul" \
  "$TMP_DIR/committed.nul" "$TMP_DIR/staged.nul" \
  "$TMP_DIR/unstaged.nul" "$TMP_DIR/untracked.nul" \
  "$TMP_DIR/selected-breadth" "$TMP_DIR/prepared-breadth" \
  "$TMP_DIR/backend-changed-selectors" "$TMP_DIR/backend-helper-seeds.nul"
snapshot_control_files "$TMP_DIR/prepared-breadth" \
  "$TMP_DIR/backend-changed-selectors" "$TMP_DIR/backend-helper-seeds.nul"
run_guarded node - "$ROOT_DIR" "$TMP_DIR/backend-helper-seeds.nul" \
  "$TMP_DIR/backend-aux-snapshot.nul" <<'JS'
const fs = require('fs');
const { spawnSync } = require('child_process');
const [root, seedsFile, outputFile] = process.argv.slice(2);
const raw = fs.readFileSync(seedsFile);
if (raw.length > 0 && raw[raw.length - 1] !== 0) process.exit(1);
const fields = [];
let start = 0;
for (let index = 0; index < raw.length; index += 1) {
  if (raw[index] !== 0) continue;
  const field = raw.subarray(start, index);
  if (field.length === 0) process.exit(1);
  fields.push(Buffer.from(field));
  start = index + 1;
}
if (fields.length % 4 !== 0) process.exit(1);
const directories = new Map();
for (let index = 0; index < fields.length; index += 4) {
  const directory = fields[index].toString('utf8');
  if (!/^backend\/src\/test\/java\/com\/pinpop(?:\/[A-Za-z_$][A-Za-z0-9_$]*)*$/.test(directory)) process.exit(1);
  directories.set(fields[index].toString('hex'), fields[index]);
}
const suffixes = [Buffer.from('Test.java'), Buffer.from('Tests.java')];
const endsWith = (value, suffix) => value.length >= suffix.length
  && value.subarray(value.length - suffix.length).equals(suffix);
const rawCandidates = new Map();
for (const directory of [...directories.values()].sort(Buffer.compare)) {
  let names;
  try {
    names = fs.readdirSync(Buffer.concat([Buffer.from(`${root}/`), directory]), { encoding: 'buffer' });
  } catch (cause) {
    console.error(`error: failed to freeze Backend auxiliary directory: ${cause.message}`);
    process.exit(1);
  }
  const matching = names.filter((name) => suffixes.some((suffix) => endsWith(name, suffix))).sort(Buffer.compare);
  for (const name of matching) {
    const relative = Buffer.concat([directory, Buffer.from('/'), name]);
    rawCandidates.set(relative.toString('hex'), relative);
  }
}
const ignored = new Set();
if (rawCandidates.size > 0) {
  const input = Buffer.concat([...rawCandidates.values()]
    .sort(Buffer.compare).flatMap((path) => [path, Buffer.from([0])]));
  const result = spawnSync('git', ['check-ignore', '--stdin', '-z'], {
    cwd: root,
    input,
    encoding: null,
    maxBuffer: Math.max(input.length * 2, 1024 * 1024),
  });
  if (![0, 1].includes(result.status) || result.error) {
    console.error('error: failed to exclude ignored Backend auxiliary paths');
    process.exit(1);
  }
  const output = result.stdout;
  if (output.length > 0 && output[output.length - 1] !== 0) process.exit(1);
  let outputStart = 0;
  for (let index = 0; index < output.length; index += 1) {
    if (output[index] !== 0) continue;
    const path = output.subarray(outputStart, index);
    if (path.length === 0 || !rawCandidates.has(path.toString('hex'))) process.exit(1);
    ignored.add(path.toString('hex'));
    outputStart = index + 1;
  }
}
const candidates = [...rawCandidates.values()]
  .filter((path) => !ignored.has(path.toString('hex')))
  .sort(Buffer.compare)
  .slice(0, 33);
const records = [];
for (const relative of candidates) {
  const absolute = Buffer.concat([Buffer.from(`${root}/`), relative]);
  let type = 'missing';
  let content = '';
  try {
    const stat = fs.lstatSync(absolute);
    if (!stat.isFile()) {
      type = 'nonregular';
    } else if (stat.size > 1024 * 1024) {
      type = 'oversized';
    } else {
      type = 'regular';
      const bytes = fs.readFileSync(absolute);
      if (bytes.length !== stat.size) {
        console.error('error: Backend auxiliary source size drifted');
        process.exit(1);
      }
      content = bytes.toString('base64');
    }
  } catch (cause) {
    if (cause?.code === 'ENOENT' || cause?.code === 'ENOTDIR') {
      type = 'missing';
    } else {
      console.error(`error: failed to freeze Backend auxiliary source: ${cause.message}`);
      process.exit(1);
    }
  }
  records.push(relative, Buffer.from(type), Buffer.from(content));
}
fs.writeFileSync(outputFile, records.length === 0
  ? Buffer.alloc(0)
  : Buffer.concat(records.flatMap((field) => [field, Buffer.from([0])])));
JS
snapshot_control_files "$TMP_DIR/backend-aux-snapshot.nul"
run_guarded node "$HARNESS_DIR/select-backend-checks.mjs" \
  select "$TMP_DIR/prepared-breadth" "$TMP_DIR/backend-changed-selectors" \
  "$TMP_DIR/backend-helper-seeds.nul" "$TMP_DIR/backend-aux-snapshot.nul" \
  "$TMP_DIR/application-breadth" "$TMP_DIR/backend-selectors"
snapshot_control_files "$TMP_DIR/application-breadth" "$TMP_DIR/backend-selectors"
run_guarded node - "$TMP_DIR/selected-breadth" "$TMP_DIR/application-breadth" \
  "$TMP_DIR/backend-selectors" "$TMP_DIR/backend-aux-snapshot.nul" \
  "$TMP_DIR/profiles" <<'JS'
const fs = require('fs');
const [selectedBreadthFile, breadthFile, selectorsFile, snapshotFile, profilesFile] = process.argv.slice(2);
const selectedBreadth = fs.readFileSync(selectedBreadthFile, 'utf8');
const breadth = fs.readFileSync(breadthFile, 'utf8');
const allowed = ['none\n', 'focused\n', 'aggregate\n'];
if (!allowed.includes(selectedBreadth) || !allowed.includes(breadth)
    || allowed.indexOf(breadth) < allowed.indexOf(selectedBreadth)) {
  console.error('error: invalid selected application breadth');
  process.exit(1);
}
const profiles = fs.readFileSync(profilesFile, 'utf8').split('\n').filter(Boolean);
const hasBackend = profiles.includes('backend-v2');
const selectorsRaw = fs.readFileSync(selectorsFile, 'utf8');
let selectors = [];
if (selectorsRaw !== '') {
  if (!selectorsRaw.endsWith('\n') || selectorsRaw.endsWith('\n\n')) process.exit(1);
  selectors = selectorsRaw.slice(0, -1).split('\n');
  const canonical = [...new Set(selectors)].sort();
  if (selectors.length > 32
      || selectors.some((value) => !/^com\.pinpop(?:\.[A-Za-z_$][A-Za-z0-9_$]*)+(?:Test|Tests)$/.test(value))
      || JSON.stringify(selectors) !== JSON.stringify(canonical)) process.exit(1);
}
if (breadth === 'focused\n' && hasBackend && selectors.length === 0) process.exit(1);
if ((breadth !== 'focused\n' || !hasBackend) && selectors.length !== 0) process.exit(1);
const snapshot = fs.readFileSync(snapshotFile);
if (snapshot.length > 0 && snapshot[snapshot.length - 1] !== 0) process.exit(1);
const fields = [];
let start = 0;
for (let index = 0; index < snapshot.length; index += 1) {
  if (snapshot[index] !== 0) continue;
  fields.push(snapshot.subarray(start, index));
  start = index + 1;
}
if (fields.length % 3 !== 0 || fields.length / 3 > 33) process.exit(1);
let previous = null;
for (let index = 0; index < fields.length; index += 3) {
  const path = fields[index];
  const type = fields[index + 1].toString('utf8');
  const content = fields[index + 2].toString('ascii');
  if (path.length === 0 || (previous !== null && Buffer.compare(previous, path) >= 0)) process.exit(1);
  if (!['regular', 'missing', 'nonregular', 'oversized'].includes(type)) process.exit(1);
  if (type === 'regular' && !/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(content)) process.exit(1);
  if (type !== 'regular' && content !== '') process.exit(1);
  previous = path;
}
JS
IFS= read -r BREADTH <"$TMP_DIR/application-breadth"
PROFILE_FILE="$TMP_DIR/profiles"
REPOSITORY_SELECTED=repository=0
MODE_PRINTED=0
# Keep the public diagnostic outside redirected component output, including
# guarded failures before lifecycle has finalized the requested mode.
exec 3>&1
# Quick has no declaration authority. Other modes become final after lifecycle.
if [ "$MODE" = quick ]; then emit_mode; fi
trap 'emit_mode; exit 1' ERR

run_guarded bash "$HARNESS_DIR/classify-bootstrap-base.sh" "$TRUSTED_ENDPOINT" \
  >"$TMP_DIR/bootstrap-state"
run_guarded node - "$TMP_DIR/bootstrap-state" <<'JS'
const { readFileSync } = require('fs');
const raw = readFileSync(process.argv[2], 'utf8');
if (raw !== 'initial\n' && raw !== 'established\n') {
  console.error('error: invalid bootstrap classification');
  process.exit(1);
}
JS
IFS= read -r BOOTSTRAP_STATE <"$TMP_DIR/bootstrap-state"
snapshot_control_files "$TMP_DIR/bootstrap-state"

PINPOP_TRUSTED_ENDPOINT="$TRUSTED_ENDPOINT" \
PINPOP_TRUSTED_MAIN="$TRUSTED_MAIN" \
PINPOP_BOOTSTRAP_STATE="$BOOTSTRAP_STATE" \
PINPOP_COMPARISON_BASE="$COMPARISON_BASE" \
  run_guarded bash "$HARNESS_DIR/validate-branch-topology.sh"

run_common_pipeline() {
  run_guarded node "$HARNESS_DIR/secret-scan.mjs" \
    "$ROOT_DIR" "$COMPARISON_BASE" \
    "$TMP_DIR/committed.nul" "$TMP_DIR/staged.nul" \
    "$TMP_DIR/unstaged.nul" "$TMP_DIR/untracked.nul"
  run_guarded node "$HARNESS_DIR/validate-current-content.mjs" \
    "$TMP_DIR/committed.nul" "$TMP_DIR/staged.nul" \
    "$TMP_DIR/unstaged.nul" "$TMP_DIR/untracked.nul" "$ROOT_DIR"
}

run_lifecycle_pipeline() {
  run_guarded node "$HARNESS_DIR/document-impact.mjs" inventory "$ROOT_DIR" "$COMPARISON_BASE" "$TMP_DIR/spec-input"
  snapshot_control_files "$TMP_DIR/spec-input/inventory.json"
  PINPOP_BASE_REF="$COMPARISON_BASE" \
  PINPOP_TRUSTED_ENDPOINT="$TRUSTED_ENDPOINT" \
  PINPOP_COMMITTED_DATASET="$TMP_DIR/committed.nul" \
  PINPOP_STAGED_DATASET="$TMP_DIR/staged.nul" \
  PINPOP_UNSTAGED_DATASET="$TMP_DIR/unstaged.nul" \
  PINPOP_UNTRACKED_DATASET="$TMP_DIR/untracked.nul" \
  PINPOP_SPEC_SELECTION_OUTPUT="$TMP_DIR/spec-input" \
    run_guarded bash "$HARNESS_DIR/validate-pr-lifecycle.sh" \
      "$COMPARISON_BASE" "$TMP_DIR/paths.nul" "$TMP_DIR/surfaces" "$BOOTSTRAP_STATE"
}

select_spec_plan() {
  snapshot_control_files "$TMP_DIR/spec-input/"*
  run_guarded node "$HARNESS_DIR/select-spec-checks.mjs" \
    "$ROOT_DIR" "$COMPARISON_BASE" "$TMP_DIR/spec-input" "$TMP_DIR/spec-plan" \
    "$MODE" "$BREADTH" "$TMP_DIR/profiles" "$TMP_DIR/shared-plan" "$REQUESTED_MODE" "$TMP_DIR/paths.nul"
  snapshot_control_files "$TMP_DIR/spec-plan/"*
  run_guarded node --input-type=module - "$TMP_DIR/spec-plan" "$HARNESS_DIR/select-policy-checks.mjs" <<'JS'
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
const { policyArguments } = await import(pathToFileURL(process.argv[3]));
const dir = process.argv[2], read = (name) => readFileSync(join(dir, name), 'utf8');
const plan = JSON.parse(read('plan.json'));
const policyArgs = policyArguments(plan.policy);
if (!Array.isArray(plan.infra) || plan.infra.some(id => !['static', 'migrator', 'source-integrity', 'runtime-tools', 'static-edge', 'ci-runner-isolation', 'gocd-policy', 'gocd-control', 'gocd-intake', 'gocd-package', 'gocd-dev', 'gocd-ops', 'my-home-assets'].includes(id)) || JSON.stringify(plan.infra) !== JSON.stringify([...new Set(plan.infra)].sort()) || read('infra-checks') !== (plan.infra.length ? plan.infra.join('\n') + '\n' : '')) throw new Error('invalid finalized infra plan');
const profiles = ['backend-v2', 'native-v1', 'shared-v1', 'shared-v2', 'web-v1'];
if (!['quick', 'scoped', 'full'].includes(plan.mode) || !['none', 'focused', 'aggregate'].includes(plan.breadth)
    || !Array.isArray(plan.profiles) || plan.profiles.some((value) => !profiles.includes(value))
    || JSON.stringify(plan.profiles) !== JSON.stringify([...new Set(plan.profiles)].sort())
    || ['repository', 'backendAggregate', 'sharedExports', 'sharedSubsumed', 'policyReuse'].some((key) => typeof plan[key] !== 'boolean')
    || !Array.isArray(plan.targets) || plan.targets.some((value) => !['backend', 'frontend', 'harness', 'native', 'repository', 'shared', 'web'].includes(value))
    || read('mode') !== `${plan.mode}\n` || read('breadth') !== `${plan.breadth}\n`
    || read('profiles') !== (plan.profiles.length ? `${plan.profiles.join('\n')}\n` : '')
    || read('shared-plan') !== `exports=${Number(plan.sharedExports)}\nsubsumed=${Number(plan.sharedSubsumed)}\n`
    || read('flags') !== `repository=${Number(plan.repository)}\nbackend-aggregate=${Number(plan.backendAggregate)}\n`
    || read('policy-args') !== (policyArgs.length ? policyArgs.join('\n') + '\n' : '')
    || (plan.breadth === 'none' && (plan.profiles.length || plan.sharedExports || plan.repository || plan.backendAggregate))
    || (plan.repository && (plan.mode !== 'full' || plan.breadth !== 'aggregate'))
    || (plan.backendAggregate && plan.breadth !== 'aggregate')) {
  console.error('error: invalid finalized spec execution plan'); process.exit(1);
}
JS
  run_guarded node - "$TMP_DIR/spec-plan/plan.json" <<'JS'
const plan = JSON.parse(require('fs').readFileSync(process.argv[2], 'utf8'));
for (const reason of plan.reasons) {
  const approval = reason.reason === 'approved target' ? `; work=${reason.work}; target=${reason.target}` : '';
  console.log(`full ${reason.axis}: ${reason.reason}; ${reason.spec || (reason.paths || []).join(', ')}${approval}`);
}
JS
  IFS= read -r MODE <"$TMP_DIR/spec-plan/mode"
  IFS= read -r BREADTH <"$TMP_DIR/spec-plan/breadth"
  { IFS= read -r SHARED_EXPORTS; IFS= read -r SHARED_SUBSUMED; } <"$TMP_DIR/spec-plan/shared-plan"
  { IFS= read -r REPOSITORY_SELECTED; IFS= read -r BACKEND_AGGREGATE; } <"$TMP_DIR/spec-plan/flags"
  PROFILE_FILE="$TMP_DIR/spec-plan/profiles"
}

prepare_current_plan() {
  run_common_pipeline
  if [ "$MODE" != quick ]; then
    run_lifecycle_pipeline
    if [ "$(node -e 'process.stdout.write(JSON.parse(require("fs").readFileSync(process.argv[1])).phase)' "$TMP_DIR/spec-input/input.json")" != closure ]; then
      IDENTITY_BASE_INPUT="$BASE_INPUT"
    fi
    assert_identity
    select_spec_plan
  else
    IDENTITY_BASE_INPUT="$BASE_INPUT"
    assert_identity
  fi
}
