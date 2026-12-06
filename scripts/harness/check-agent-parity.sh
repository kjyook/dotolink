#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(CDPATH= cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
ROOT_DIR="${PINPOP_ROOT_DIR:-$SCRIPT_DIR/../..}"
ROOT_DIR="$(CDPATH= cd "$ROOT_DIR" && pwd -P)"
cd "$ROOT_DIR"

EXPECTED_ROLES=(planner verifier reviewer)
EXPECTED_SKILLS=(plan-feature implement-from-spec verify-from-spec review-from-spec pre-pr-check)
EXPECTED_CLAUDE_RULES=(backend infra native sdd shared specs web)
INITIAL_WORK_ANCHOR='initial spec PR의 모든 work item은 `Planned`'
REAPPROVAL_WORK_ANCHOR='material reapproval spec PR의 work item은 `Planned` 또는 `Superseded`'
TERMINAL_WORK_ANCHOR='closure와 execution snapshot은 live `Merged`와 frozen `Superseded`'
CURRENT_DIFF_ANCHOR='Validation authority: current-diff-v2'
EVIDENCE_BINDING_ANCHOR='Work evidence binding: exact comparison base V and current candidate'
LEGACY_COMPATIBILITY_ANCHOR='Legacy compatibility: base-relative byte-identical inert metadata'
SPEC_VALIDATION_ANCHOR='Validation contract: spec-impact-v1'
EXPECTED_INFRA_RULE_PATHS=(
  "infra/**" "terraform/**" "deploy/**" "ops/**" "helm/**" "k8s/**" "kubernetes/**" "charts/**"
  "**/infra/**" "**/terraform/**" "**/deploy/**" "**/ops/**" "**/helm/**" "**/k8s/**" "**/kubernetes/**" "**/charts/**"
  ".github/workflows/**" ".github/actions/**" "scripts/deploy*" "scripts/migrate*"
  "**/scripts/deploy*" "**/scripts/migrate*"
  "backend/**/db/migration/**" "backend/**/db/changelog/**" "backend/migrations/**"
  "db/migration/**" "db/migrations/**" "db/changelog/**"
  "database/migration/**" "database/migrations/**" "database/changelog/**"
  "migrations/**" "prisma/migrations/**" "supabase/migrations/**"
  "**/db/migration/**" "**/db/migrations/**" "**/db/changelog/**"
  "**/database/migration/**" "**/database/migrations/**" "**/database/changelog/**"
  "**/migrations/**" "**/prisma/migrations/**" "**/supabase/migrations/**"
  "Dockerfile" "Dockerfile.*" "Containerfile" "Containerfile.*" ".dockerignore"
  "docker-compose*.yml" "docker-compose*.yaml" "compose*.yml" "compose*.yaml"
  "fly.toml" "vercel.json" "netlify.toml" "render.yaml" "Procfile"
  "**/Dockerfile" "**/Dockerfile.*" "**/Containerfile" "**/Containerfile.*" "**/.dockerignore"
  "**/docker-compose*.yml" "**/docker-compose*.yaml" "**/compose*.yml" "**/compose*.yaml"
  "**/fly.toml" "**/vercel.json" "**/netlify.toml" "**/render.yaml" "**/Procfile"
)
failed=0
TMP_ROOT="${TMPDIR:-/tmp}"
TMP_DIR="$(mktemp -d "$TMP_ROOT/pinpop-agent-parity.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT HUP INT TERM

error() {
  echo "error: $*" >&2
  failed=1
}

path_has_hidden_index_flag() {
  local path="$1"
  local line tag
  while IFS= read -r line; do
    [ -n "$line" ] || continue
    tag="${line:0:1}"
    case "$tag" in
      S|[a-z]) return 0 ;;
    esac
  done < <(git ls-files -v -- "$path" 2>/dev/null || true)
  return 1
}

is_parity_control_path() {
  case "$1" in
    AGENTS.md|CLAUDE.md|.codex/config.toml|.claude/settings.json|docs/harness/sdd.md|\
    .codex/agents/*|.agents/skills/*|.claude/agents/*|.claude/skills/*|\
    .claude/rules/*|docs/harness/roles/*) return 0 ;;
    *) return 1 ;;
  esac
}

validate_parity_control_source() {
  local path="$1"
  is_parity_control_path "$path" || return 0
  if { [ -e "$path" ] || [ -L "$path" ]; } \
    && { [ ! -f "$path" ] || [ -L "$path" ] || [ -x "$path" ]; }; then
    error "$path: parity controls must be non-executable regular files inside the worktree"
    return
  fi
  if path_has_hidden_index_flag "$path"; then
    error "$path: hidden index flags are forbidden for parity controls"
    return
  fi
  if ! git diff --quiet "$BASE_REF" HEAD -- "$path"; then
    if ! git diff --cached --quiet HEAD -- "$path" \
      || ! git diff --quiet HEAD -- "$path"; then
      error "$path: committed parity control must match its HEAD, index and worktree snapshots"
    fi
  elif ! git diff --cached --quiet HEAD -- "$path" \
    && ! git diff --quiet -- "$path"; then
    error "$path: committed or staged parity control must match its worktree snapshot"
  fi
}

BASE_REF="${PINPOP_BASE_REF:-origin/develop}"
if ! git rev-parse --verify --quiet "$BASE_REF^{commit}" >/dev/null; then
  echo "error: parity base ref not found: $BASE_REF" >&2
  exit 1
fi
verify_package_interface() {
  local root="${1:-$ROOT_DIR}"
  local base="${2:-${PINPOP_BASE_REF:-origin/develop}}"
  node - "$root" "$base" <<'JS'
const fs = require('fs');
const { spawnSync } = require('child_process');
const [root, base] = process.argv.slice(2);
const expected = {
  'harness:quick': 'bash scripts/harness/harness-quick.sh',
  'harness:scoped': 'bash scripts/harness/harness-scoped.sh',
  'harness:full': 'bash scripts/harness/harness-full.sh',
  'harness:check': 'bash scripts/harness/pre-pr-check.sh',
  'harness:validate': 'bash scripts/harness/validate-specs.sh && bash scripts/harness/validate-work-items.sh && bash scripts/harness/validate-executions.sh',
  'harness:agents': 'bash scripts/harness/check-agent-parity.sh',
  'harness:secrets': 'bash scripts/harness/check-secrets.sh',
  'harness:test': 'bash scripts/harness/test-policy.sh',
};

function git(args, encoding = 'utf8') {
  const result = spawnSync('git', args, { cwd: root, encoding });
  if (result.status !== 0) {
    process.stderr.write(result.stderr || 'root package Git query failed\n');
    process.exit(1);
  }
  return result.stdout;
}
function requireGitMode(label, args) {
  const output = git(args).trim();
  const match = output.match(/^100644 (?:blob )?[0-9a-f]{40}(?: 0)?\tpackage\.json$/);
  if (!match) {
    console.error(`${label} root package must be a stage-0 Git 100644 blob`);
    process.exit(1);
  }
}
function changed(args) {
  const result = spawnSync('git', ['diff', '--quiet', ...args], { cwd: root });
  if (result.status === 0) return false;
  if (result.status === 1) return true;
  process.exit(1);
}
function parse(label, source) {
  try { return JSON.parse(source); }
  catch (cause) {
    console.error(`${label} root package is not valid JSON: ${cause.message}`);
    process.exit(1);
  }
}
function validate(label, manifest) {
  const actual = Object.fromEntries(Object.entries(manifest.scripts || {})
    .filter(([name]) => name.startsWith('harness:')));
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    console.error(`${label} root package harness scripts do not match the canonical four plus exact compatibility aliases`);
    process.exit(1);
  }

}

requireGitMode('base', ['ls-tree', base, '--', 'package.json']);
requireGitMode('HEAD', ['ls-tree', 'HEAD', '--', 'package.json']);
requireGitMode('index', ['ls-files', '--stage', '--', 'package.json']);
const worktreePath = `${root}/package.json`;
const worktreeStat = fs.lstatSync(worktreePath);
if (!worktreeStat.isFile() || worktreeStat.isSymbolicLink() || (worktreeStat.mode & 0o111) !== 0) {
  console.error('worktree root package must be a non-executable regular file');
  process.exit(1);
}
parse('base', git(['show', `${base}:package.json`]));
const sources = [['worktree', fs.readFileSync(worktreePath, 'utf8')]];
if (changed([base, 'HEAD', '--', 'package.json'])) {
  sources.push(['HEAD', git(['show', 'HEAD:package.json'])]);
}
if (changed(['--cached', 'HEAD', '--', 'package.json'])) {
  sources.push(['index', git(['show', ':package.json'])]);
}
for (const [label, source] of sources) validate(label, parse(label, source));
JS
}

if ! verify_package_interface "$ROOT_DIR" "$BASE_REF"; then
  error "root package interface validation failed"
fi

PARITY_DATASETS=(
  "${PINPOP_COMMITTED_DATASET:-}"
  "${PINPOP_STAGED_DATASET:-}"
  "${PINPOP_UNSTAGED_DATASET:-}"
  "${PINPOP_UNTRACKED_DATASET:-}"
)
provided_datasets=0
for dataset in "${PARITY_DATASETS[@]}"; do
  [ -z "$dataset" ] || provided_datasets=$((provided_datasets + 1))
done
if [ "$provided_datasets" -ne 0 ] && [ "$provided_datasets" -ne 4 ]; then
  echo "error: parity source datasets must be supplied as one complete frozen set" >&2
  exit 1
fi
if [ "$provided_datasets" -eq 0 ]; then
  PARITY_DATASETS=(
    "$TMP_DIR/committed.nul" "$TMP_DIR/staged.nul"
    "$TMP_DIR/unstaged.nul" "$TMP_DIR/untracked.nul"
  )
  git diff --no-ext-diff --no-textconv --no-renames --name-only -z "$BASE_REF"..HEAD -- >"${PARITY_DATASETS[0]}"
  git diff --cached --no-ext-diff --no-textconv --no-renames --name-only -z HEAD -- >"${PARITY_DATASETS[1]}"
  git diff --no-ext-diff --no-textconv --no-renames --name-only -z -- >"${PARITY_DATASETS[2]}"
  git ls-files --others --exclude-standard -z -- >"${PARITY_DATASETS[3]}"
fi
for dataset in "${PARITY_DATASETS[@]}"; do
  [ -f "$dataset" ] || {
    echo "error: parity source dataset not found: $dataset" >&2
    exit 1
  }
  while IFS= read -r -d '' control_path; do
    validate_parity_control_source "$control_path"
  done <"$dataset"
done

require_reference() {
  local file="$1"
  local expected="$2"
  if [ ! -f "$file" ] || ! grep -Fq "$expected" "$file"; then
    error "$file must reference $expected"
  fi
}

is_safe_plain_yaml_scalar() {
  node - "$1" <<'JS'
const value = process.argv[2];
if (!/^[\p{L}\p{N}][\p{L}\p{N} ._()\/+-]*$/u.test(value)) process.exit(1);
JS
}

utf8_description_record() {
  node - "$1" "$2" "$3" <<'JS'
const fs = require('fs');
const { TextDecoder } = require('util');

const [file, lineNumberText, format] = process.argv.slice(2);
const lineNumber = Number(lineNumberText);
const patterns = {
  toml: /^description = "([^"\r\n]+)"$/u,
  yaml: /^description: ([^\r\n]+)$/u,
};
const pattern = patterns[format];

let source = '';
try {
  source = new TextDecoder('utf-8', { fatal: true }).decode(fs.readFileSync(file));
} catch {
  process.stdout.write('\n0\n');
  process.exit(0);
}

if (!Number.isInteger(lineNumber) || lineNumber < 1 || !pattern) {
  process.stdout.write('\n0\n');
  process.exit(0);
}

const lines = source.split('\n');
const exactMatch = lines[lineNumber - 1]?.match(pattern);
const matchCount = lines.reduce((count, line) => count + (pattern.test(line) ? 1 : 0), 0);
process.stdout.write(`${exactMatch?.[1] ?? ''}\n${matchCount}\n`);
JS
}

expected_claude_rule_sha256() {
  case "$1" in
    backend) printf '%s\n' '5a28e10cf3b3f90262aab85c82194751a2a4bc0bae65c196ac0a21c02c3c0b8a' ;;
    infra) printf '%s\n' '86ecd34b92ec11da87599b7c8ea6e04a62859da4d0e5ce7fa639732290e4bebc' ;;
    native) printf '%s\n' '5ec60167535fb7c81d78592dd767fd480b94e58778ad896152de776fe5f996c5' ;;
    sdd) printf '%s\n' '7a3b765329799f747677ccb7910ab86ae6283d579a86229dd18d67b5f80881b4' ;;
    shared) printf '%s\n' '71ba1047108431a1592e35680da80bedd0e418d370a625b5d71fff4d5ad6aac9' ;;
    specs) printf '%s\n' '0f7d945007d8b356f2e87760d78ad9fdfd413063b26eddeed6f0a075e71a14fb' ;;
    web) printf '%s\n' '56428a68d8e29f4b68a826802fb2d6871e8aa8471654fe940e401174e7a354f9' ;;
    *) return 1 ;;
  esac
}

file_sha256() {
  node - "$1" <<'JS'
const crypto = require('crypto');
const fs = require('fs');
process.stdout.write(crypto.createHash('sha256').update(fs.readFileSync(process.argv[2])).digest('hex'));
JS
}

validate_paths_frontmatter() {
  local file="$1"
  shift
  local expected actual
  expected="$(
    printf '%s\n' '---' 'paths:'
    for path in "$@"; do
      printf '  - "%s"\n' "$path"
    done
    printf '%s\n' '---'
  )"
  actual="$(awk '
    { print }
    /^---$/ { delimiters++; if (delimiters == 2) exit }
  ' "$file" 2>/dev/null || true)"
  if [ "$actual" != "$expected" ] \
    || [ "$(grep -c '^---$' "$file" 2>/dev/null || true)" -ne 2 ]; then
    error "$file must use its canonical paths frontmatter structure"
  fi
}

compare_set() {
  local label="$1"
  local expected="$2"
  local actual="$3"
  if [ "$expected" != "$actual" ]; then
    error "$label set drifted; expected [$expected], found [$actual]"
  fi
}

sorted_words() {
  printf '%s\n' "$@" | sort | tr '\n' ' ' | sed 's/[[:space:]]*$//'
}

file_stems() {
  local dir="$1"
  local extension="$2"
  if [ ! -d "$dir" ]; then
    return
  fi
  find "$dir" -mindepth 1 -maxdepth 1 -name "*.$extension" \
    | sed -E "s#^.*/##; s#\\.$extension\$##" \
    | sort \
    | tr '\n' ' ' \
    | sed 's/[[:space:]]*$//'
}

directory_names() {
  local dir="$1"
  if [ ! -d "$dir" ]; then
    return
  fi
  find "$dir" -mindepth 1 -maxdepth 1 \
    | sed -E 's#^.*/##' \
    | sort \
    | tr '\n' ' ' \
    | sed 's/[[:space:]]*$//'
}

expected_roles="$(sorted_words "${EXPECTED_ROLES[@]}")"
expected_agent_names="$(printf 'pinpop-%s\n' "${EXPECTED_ROLES[@]}" | sort | tr '\n' ' ' | sed 's/[[:space:]]*$//')"
expected_skills="$(sorted_words "${EXPECTED_SKILLS[@]}")"
expected_claude_rules="$(sorted_words "${EXPECTED_CLAUDE_RULES[@]}")"

for regular_file in AGENTS.md CLAUDE.md .codex/config.toml .claude/settings.json .claude/rules/infra.md; do
  if [ ! -f "$regular_file" ] || [ -L "$regular_file" ]; then
    error "$regular_file must be a regular repository file, not a symlink"
  fi
done

expected_infra_rule_paths="$(printf '%s\n' "${EXPECTED_INFRA_RULE_PATHS[@]}")"
actual_infra_rule_paths="$(sed -nE 's/^  - "([^"]+)"$/\1/p' .claude/rules/infra.md 2>/dev/null || true)"
if [ "$actual_infra_rule_paths" != "$expected_infra_rule_paths" ]; then
  error ".claude/rules/infra.md path routing drifted from the canonical high-risk set"
fi
expected_infra_rule_frontmatter="$(
  printf '%s\n' '---' 'paths:'
  for path in "${EXPECTED_INFRA_RULE_PATHS[@]}"; do
    printf '  - "%s"\n' "$path"
  done
  printf '%s\n' '---'
)"
actual_infra_rule_frontmatter="$(awk '
  { print }
  /^---$/ { delimiters++; if (delimiters == 2) exit }
' .claude/rules/infra.md 2>/dev/null || true)"
if [ "$actual_infra_rule_frontmatter" != "$expected_infra_rule_frontmatter" ] \
  || [ "$(grep -c '^---$' .claude/rules/infra.md 2>/dev/null || true)" -ne 2 ]; then
  error ".claude/rules/infra.md must use the canonical paths frontmatter structure"
fi
require_reference .claude/rules/infra.md "docs/rules/surfaces/infra.md"

compare_set "shared role" "$expected_roles" "$(file_stems docs/harness/roles md)"
compare_set "Codex role adapter" "$expected_agent_names" "$(file_stems .codex/agents toml)"
compare_set "Claude role adapter" "$expected_agent_names" "$(file_stems .claude/agents md)"
compare_set "Codex workflow skill" "$expected_skills" "$(directory_names .agents/skills)"
compare_set "Claude workflow skill" "$expected_skills" "$(directory_names .claude/skills)"
compare_set "Claude rule" "$expected_claude_rules" "$(file_stems .claude/rules md)"

for claude_rule in "${EXPECTED_CLAUDE_RULES[@]}"; do
  if [ ! -f ".claude/rules/$claude_rule.md" ] || [ -L ".claude/rules/$claude_rule.md" ]; then
    error ".claude/rules/$claude_rule.md must be a regular repository file"
  elif [ "$(file_sha256 ".claude/rules/$claude_rule.md")" != "$(expected_claude_rule_sha256 "$claude_rule")" ]; then
    error ".claude/rules/$claude_rule.md content drifted from the canonical loader"
  fi
done

validate_paths_frontmatter .claude/rules/backend.md "backend/**"
validate_paths_frontmatter .claude/rules/web.md "frontend/apps/web/**"
validate_paths_frontmatter .claude/rules/native.md "frontend/apps/native/**"
validate_paths_frontmatter .claude/rules/shared.md "frontend/packages/**"
validate_paths_frontmatter .claude/rules/specs.md \
  "docs/specs/**" \
  "docs/rules/domains/**" \
  "scripts/harness/validate-specs.sh" \
  "scripts/harness/validate-work-items.sh"
require_reference .claude/rules/backend.md "docs/rules/surfaces/backend.md"
require_reference .claude/rules/web.md "docs/rules/surfaces/web.md"
require_reference .claude/rules/native.md "docs/rules/surfaces/native.md"
require_reference .claude/rules/shared.md "docs/rules/surfaces/shared.md"
for specs_reference in \
  "docs/harness/sdd.md" \
  "docs/rules/domains/README.md" \
  "docs/specs/README.md" \
  "docs/specs/templates/spec.template.md" \
  "docs/specs/templates/work-item.template.md" \
  "docs/specs/templates/review.template.md"; do
  require_reference .claude/rules/specs.md "$specs_reference"
done
if [ "$(sed -n '1p' .claude/rules/sdd.md 2>/dev/null || true)" != "# PinPop SDD Loader" ]; then
  error ".claude/rules/sdd.md must use the canonical global loader title"
fi
for sdd_gate in \
  "docs/harness/sdd.md" \
  "docs/rules/product-principles.md" \
  "docs/rules/domains/README.md" \
  'Status: Approved' \
  'Approval: Approved' \
  'Approved by' \
  'Approved at' \
  'Approval reference' \
  'work-items/*.md' \
  '정확히 한 declared live work item' \
  'source 없는 aggregate closure PR'; do
  require_reference .claude/rules/sdd.md "$sdd_gate"
done

for current_diff_contract in \
  docs/harness/sdd.md \
  docs/harness/roles/planner.md \
  docs/harness/roles/verifier.md \
  docs/harness/roles/reviewer.md \
  .agents/skills/plan-feature/SKILL.md \
  .agents/skills/implement-from-spec/SKILL.md \
  .agents/skills/verify-from-spec/SKILL.md \
  .agents/skills/review-from-spec/SKILL.md \
  .agents/skills/pre-pr-check/SKILL.md \
  .claude/skills/plan-feature/SKILL.md \
  .claude/skills/implement-from-spec/SKILL.md \
  .claude/skills/verify-from-spec/SKILL.md \
  .claude/skills/review-from-spec/SKILL.md \
  .claude/skills/pre-pr-check/SKILL.md
do
  require_reference "$current_diff_contract" "$CURRENT_DIFF_ANCHOR"
  require_reference "$current_diff_contract" "$SPEC_VALIDATION_ANCHOR"
done
for evidence_contract in \
  docs/harness/sdd.md \
  docs/harness/roles/verifier.md \
  .agents/skills/implement-from-spec/SKILL.md \
  .agents/skills/verify-from-spec/SKILL.md \
  .claude/skills/implement-from-spec/SKILL.md \
  .claude/skills/verify-from-spec/SKILL.md
do
  require_reference "$evidence_contract" "$EVIDENCE_BINDING_ANCHOR"
done
for legacy_contract in \
  docs/harness/sdd.md \
  docs/harness/roles/planner.md \
  docs/harness/roles/verifier.md \
  docs/harness/roles/reviewer.md \
  .agents/skills/plan-feature/SKILL.md \
  .agents/skills/implement-from-spec/SKILL.md \
  .agents/skills/verify-from-spec/SKILL.md \
  .agents/skills/review-from-spec/SKILL.md \
  .agents/skills/pre-pr-check/SKILL.md \
  .claude/skills/plan-feature/SKILL.md \
  .claude/skills/implement-from-spec/SKILL.md \
  .claude/skills/verify-from-spec/SKILL.md \
  .claude/skills/review-from-spec/SKILL.md \
  .claude/skills/pre-pr-check/SKILL.md
do
  require_reference "$legacy_contract" "$LEGACY_COMPATIBILITY_ANCHOR"
done

for shared_reference in \
  "docs/harness/sdd.md" \
  "docs/rules/product-principles.md" \
  "docs/specs/features/<feature-slug>/spec.md" \
  "docs/specs/features/<feature-slug>/work-items/*.md" \
  "docs/decisions/" \
  "docs/architecture/current-state.md" \
  "docs/rules/domains/README.md" \
  "docs/rules/surfaces/" \
  "docs/harness/roles/"; do
  require_reference AGENTS.md "$shared_reference"
  require_reference CLAUDE.md "$shared_reference"
done
require_reference AGENTS.md ".codex/agents/"
require_reference AGENTS.md ".agents/skills/*/SKILL.md"
require_reference CLAUDE.md ".claude/agents/"
require_reference CLAUDE.md ".claude/skills/*/SKILL.md"
require_reference AGENTS.md "aggregate closure PR"
require_reference CLAUDE.md "aggregate closure PR"
for lifecycle_contract in AGENTS.md CLAUDE.md .claude/rules/sdd.md; do
  require_reference "$lifecycle_contract" "$INITIAL_WORK_ANCHOR"
  require_reference "$lifecycle_contract" "$REAPPROVAL_WORK_ANCHOR"
  require_reference "$lifecycle_contract" "$TERMINAL_WORK_ANCHOR"
done

if [ -f AGENTS.md ] && [ -f CLAUDE.md ]; then
  sed \
    -e 's/Claude Code/TOOL/g' \
    -e 's/Claude/TOOL/g' \
    -e 's/Codex/TOOL/g' \
    -e 's#\.codex/agents/#.tool/agents/#g' \
    -e 's#\.agents/skills/#.tool/skills/#g' \
    AGENTS.md >"$TMP_DIR/agents-entrypoint"
  sed \
    -e 's/Claude Code/TOOL/g' \
    -e 's/Claude/TOOL/g' \
    -e 's/Codex/TOOL/g' \
    -e 's#\.claude/agents/#.tool/agents/#g' \
    -e 's#\.claude/skills/#.tool/skills/#g' \
    CLAUDE.md >"$TMP_DIR/claude-entrypoint"
  if ! cmp -s "$TMP_DIR/agents-entrypoint" "$TMP_DIR/claude-entrypoint"; then
    error "AGENTS.md and CLAUDE.md lifecycle/command contracts drifted"
  fi
fi

expected_config="$(printf '[agents]\nmax_threads = 4\nmax_depth = 1\n')"
if [ ! -f .codex/config.toml ] || [ -L .codex/config.toml ]; then
  error ".codex/config.toml is missing"
elif [ "$(cat .codex/config.toml)" != "$expected_config" ]; then
  error ".codex/config.toml must use the canonical [agents] configuration"
fi

if [ ! -f .claude/settings.json ] || [ -L .claude/settings.json ]; then
  error ".claude/settings.json is missing"
elif ! node - .claude/settings.json <<'JS'
const fs = require('fs');
const file = process.argv[2];
const source = fs.readFileSync(file, 'utf8');
let value;
try {
  value = JSON.parse(source);
} catch (error) {
  console.error(`error: ${file} is not valid JSON: ${error.message}`);
  process.exit(1);
}
const deny = [
  'Read(./.env)', 'Read(./**/.env)',
  'Read(./.env.local)', 'Read(./**/.env.local)',
  'Read(./.env.development)', 'Read(./**/.env.development)',
  'Read(./.env.development.local)', 'Read(./**/.env.development.local)',
  'Read(./.env.production)', 'Read(./**/.env.production)',
  'Read(./.env.production.local)', 'Read(./**/.env.production.local)',
  'Read(./.env.test)', 'Read(./**/.env.test)',
  'Read(./.env.test.local)', 'Read(./**/.env.test.local)',
  'Read(./secrets/**)', 'Read(./**/secrets/**)',
  'Read(./**/*.jks)', 'Read(./**/*.p8)', 'Read(./**/*.p12)',
  'Read(./**/*.mobileprovision)', 'Read(./**/*.pem)', 'Read(./**/*.key)',
  'Edit(./.env)', 'Edit(./**/.env)',
  'Edit(./.env.local)', 'Edit(./**/.env.local)',
  'Edit(./.env.development)', 'Edit(./**/.env.development)',
  'Edit(./.env.development.local)', 'Edit(./**/.env.development.local)',
  'Edit(./.env.production)', 'Edit(./**/.env.production)',
  'Edit(./.env.production.local)', 'Edit(./**/.env.production.local)',
  'Edit(./.env.test)', 'Edit(./**/.env.test)',
  'Edit(./.env.test.local)', 'Edit(./**/.env.test.local)',
  'Edit(./secrets/**)', 'Edit(./**/secrets/**)',
  'Edit(./**/*.jks)', 'Edit(./**/*.p8)', 'Edit(./**/*.p12)',
  'Edit(./**/*.mobileprovision)', 'Edit(./**/*.pem)', 'Edit(./**/*.key)',
  'Bash(rm -rf *)', 'Bash(git push --force*)',
  'Bash(terraform apply*)', 'Bash(terraform destroy*)'
];
const topKeys = Object.keys(value);
const permissionKeys = value.permissions && Object.keys(value.permissions);
const canonical = JSON.stringify(value, null, 2) + '\n';
const valid =
  canonical === source &&
  JSON.stringify(topKeys) === JSON.stringify(['$schema', 'permissions']) &&
  value.$schema === 'https://json.schemastore.org/claude-code-settings.json' &&
  JSON.stringify(permissionKeys) === JSON.stringify(['disableBypassPermissionsMode', 'deny']) &&
  value.permissions.disableBypassPermissionsMode === 'disable' &&
  JSON.stringify(value.permissions.deny) === JSON.stringify(deny);
if (!valid) {
  console.error(`error: ${file} drifted from the canonical safety settings`);
  process.exit(1);
}
JS
then
  error ".claude/settings.json validation failed"
fi

for role in "${EXPECTED_ROLES[@]}"; do
  expected_name="pinpop-$role"
  shared_contract="docs/harness/roles/$role.md"
  codex_adapter=".codex/agents/$expected_name.toml"
  claude_adapter=".claude/agents/$expected_name.md"
  if [ ! -f "$shared_contract" ] || [ -L "$shared_contract" ] \
    || [ ! -f "$codex_adapter" ] || [ -L "$codex_adapter" ] \
    || [ ! -f "$claude_adapter" ] || [ -L "$claude_adapter" ]; then
    error "$expected_name contracts and adapters must be regular files, not symlinks"
    continue
  fi

  {
    IFS= read -r codex_description
    IFS= read -r codex_description_count
  } < <(utf8_description_record "$codex_adapter" 2 toml)
  {
    IFS= read -r claude_description
    IFS= read -r claude_description_count
  } < <(utf8_description_record "$claude_adapter" 3 yaml)
  [ -n "$codex_description" ] \
    && [ "$codex_description_count" -eq 1 ] \
    || error "$codex_adapter requires exactly one canonical description on line 2"
  [ -n "$claude_description" ] \
    && [ "$claude_description_count" -eq 1 ] \
    || error "$claude_adapter requires exactly one canonical description on line 3"
  [ "$codex_description" = "$claude_description" ] || error "$expected_name descriptions must match"
  is_safe_plain_yaml_scalar "$codex_description" \
    || error "$expected_name description must use the canonical YAML-safe plain scalar character set"
  [ "$(sed -n '1p' "$codex_adapter")" = "name = \"$expected_name\"" ] || error "$codex_adapter has an invalid canonical name"
  [ "$(sed -n '3p' "$codex_adapter")" = "sandbox_mode = \"$([ "$role" = planner ] && printf 'read-only' || printf 'workspace-write')\"" ] \
    || error "$codex_adapter has an invalid sandbox_mode"
  [ "$(sed -n '4p' "$codex_adapter")" = 'developer_instructions = """' ] || error "$codex_adapter must start canonical developer_instructions on line 4"
  [ "$(tail -1 "$codex_adapter")" = '"""' ] || error "$codex_adapter must end its developer_instructions delimiter"
  [ "$(grep -c '^developer_instructions = """$' "$codex_adapter" || true)" -eq 1 ] || error "$codex_adapter must declare developer_instructions exactly once"
  [ "$(grep -c '^"""$' "$codex_adapter" || true)" -eq 1 ] || error "$codex_adapter must close developer_instructions exactly once"
  [ "$(grep -o '"""' "$codex_adapter" | wc -l | tr -d ' ')" -eq 2 ] \
    || error "$codex_adapter must contain exactly one TOML multiline string boundary pair"
  codex_body="$(sed -n '5,$p' "$codex_adapter" | sed '$d')"
  if grep -Fq '\' <<<"$codex_body"; then
    error "$codex_adapter developer_instructions must not contain TOML backslash escapes"
  fi
  require_reference "$codex_adapter" "$shared_contract"
  require_reference "$codex_adapter" "docs/harness/sdd.md"

  [ "$(sed -n '1p' "$claude_adapter")" = '---' ] || error "$claude_adapter frontmatter must start on line 1"
  [ "$(sed -n '2p' "$claude_adapter")" = "name: $expected_name" ] || error "$claude_adapter has an invalid canonical name"
  [ "$(sed -n '7p' "$claude_adapter")" = '---' ] || error "$claude_adapter frontmatter must end on line 7"
  [ "$(grep -c '^---$' "$claude_adapter" || true)" -eq 2 ] || error "$claude_adapter must contain exactly two frontmatter delimiters"
  require_reference "$claude_adapter" "$shared_contract"
  require_reference "$claude_adapter" "docs/harness/sdd.md"
  require_reference "$shared_contract" "$INITIAL_WORK_ANCHOR"
  require_reference "$shared_contract" "$REAPPROVAL_WORK_ANCHOR"
  require_reference "$shared_contract" "$TERMINAL_WORK_ANCHOR"
  if [ "$role" = planner ]; then
    [ "$(sed -n '4p' "$claude_adapter")" = 'tools: Read, Grep, Glob' ] || error "$claude_adapter planner tool set drifted"
    [ "$(sed -n '5p' "$claude_adapter")" = 'disallowedTools: Write, Edit, NotebookEdit, Bash, Agent' ] || error "$claude_adapter planner deny set drifted"
    [ "$(sed -n '6p' "$claude_adapter")" = 'permissionMode: plan' ] || error "$claude_adapter planner permission mode drifted"
  else
    [ "$(sed -n '4p' "$claude_adapter")" = 'tools: Read, Grep, Glob, Bash' ] || error "$claude_adapter verification tool set drifted"
    [ "$(sed -n '5p' "$claude_adapter")" = 'disallowedTools: Write, Edit, NotebookEdit, Agent' ] || error "$claude_adapter verification deny set drifted"
    [ "$(sed -n '6p' "$claude_adapter")" = 'permissionMode: default' ] || error "$claude_adapter verification permission mode drifted"
  fi
  case "$role" in
    planner)
      require_reference "$shared_contract" "one-or-more merge-safe work item"
      require_reference "$shared_contract" "docs/rules/domains/README.md"
      require_reference "$shared_contract" "affected domain"
      ;;
    verifier)
      require_reference "$shared_contract" 'exact Approved `develop` first-parent ref'
      require_reference "$shared_contract" "live work merge ref"
      require_reference "$shared_contract" 'item이 아직 `Planned`인 Approved contract'
      ;;
    reviewer)
      require_reference "$shared_contract" "exact Approved ref"
      require_reference "$shared_contract" "live work merge ref"
      ;;
  esac
done

for skill in "${EXPECTED_SKILLS[@]}"; do
  codex_skill=".agents/skills/$skill/SKILL.md"
  claude_skill=".claude/skills/$skill/SKILL.md"
  openai_yaml=".agents/skills/$skill/agents/openai.yaml"
  if [ -L ".agents/skills/$skill" ] || [ -L ".agents/skills/$skill/agents" ] \
    || [ -L ".claude/skills/$skill" ] \
    || [ ! -f "$codex_skill" ] || [ -L "$codex_skill" ] \
    || [ ! -f "$claude_skill" ] || [ -L "$claude_skill" ] \
    || [ ! -f "$openai_yaml" ] || [ -L "$openai_yaml" ]; then
    error "required workflow skill artifact is missing for $skill"
    continue
  fi
  cmp -s "$codex_skill" "$claude_skill" || error "$skill SKILL.md content drifted between Codex and Claude"
  [ "$(sed -n '1p' "$codex_skill")" = '---' ] || error "$codex_skill frontmatter must start on line 1"
  [ "$(sed -n '2p' "$codex_skill")" = "name: $skill" ] || error "$codex_skill name must match its directory"
  {
    IFS= read -r description
    IFS= read -r description_count
  } < <(utf8_description_record "$codex_skill" 3 yaml)
  [ -n "$description" ] && [ "$description_count" -eq 1 ] || error "$codex_skill requires a description"
  is_safe_plain_yaml_scalar "$description" \
    || error "$codex_skill description must use the canonical YAML-safe plain scalar character set"
  [ "$(sed -n '4p' "$codex_skill")" = '---' ] || error "$codex_skill frontmatter must contain only name and description"
  [ "$(grep -c '^---$' "$codex_skill" || true)" -eq 2 ] || error "$codex_skill must contain exactly two frontmatter delimiters"
  if ! tail -n +5 "$codex_skill" | grep -E '[^[:space:]]' >/dev/null; then
    error "$codex_skill requires a non-empty body"
  fi
  if grep -Eqi '^[[:space:]-]*(TODO|TBD)([[:space:].!?])*$' "$codex_skill"; then
    error "$codex_skill contains an unresolved placeholder"
  fi
  require_reference "$codex_skill" "$INITIAL_WORK_ANCHOR"
  require_reference "$codex_skill" "$REAPPROVAL_WORK_ANCHOR"
  require_reference "$codex_skill" "$TERMINAL_WORK_ANCHOR"

  [ "$(wc -l <"$openai_yaml" | tr -d ' ')" -eq 4 ] || error "$openai_yaml must use the four-line canonical interface schema"
  [ "$(sed -n '1p' "$openai_yaml")" = 'interface:' ] || error "$openai_yaml must start with interface:"
  display_name="$(sed -nE '2s/^  display_name: "([^"]+)"$/\1/p' "$openai_yaml")"
  short_description="$(sed -nE '3s/^  short_description: "([^"]+)"$/\1/p' "$openai_yaml")"
  default_prompt="$(sed -nE '4s/^  default_prompt: "([^"]+)"$/\1/p' "$openai_yaml")"
  [ -n "$display_name" ] || error "$openai_yaml requires a quoted display_name"
  if [ "${#short_description}" -lt 25 ] || [ "${#short_description}" -gt 64 ]; then
    error "$openai_yaml short_description must be 25-64 characters"
  fi
  [ -n "$default_prompt" ] || error "$openai_yaml requires a quoted default_prompt"
  for quoted_value in "$display_name" "$short_description" "$default_prompt"; do
    if grep -Fq '\' <<<"$quoted_value"; then
      error "$openai_yaml quoted values must not contain YAML backslash escapes"
    fi
  done
  printf '%s' "$default_prompt" | grep -Fq "\$$skill" || error "$openai_yaml default_prompt must explicitly reference \$$skill"
  case "$skill" in
    plan-feature)
      require_reference "$codex_skill" 'work-items/<work-id>.md'
      require_reference "$codex_skill" "spec PR"
      require_reference "$codex_skill" "docs/rules/domains/README.md"
      require_reference "$codex_skill" "## Domain Impact"
      ;;
    implement-from-spec)
      require_reference "$codex_skill" "## Work PR Start Gate"
      require_reference "$codex_skill" "## Closure Preparation"
      require_reference "$codex_skill" 'Work item은 아직 `Planned`로 둔 채'
      require_reference "$codex_skill" 'Pass이면 main agent가 verifier 근거'
      ;;
    verify-from-spec)
      require_reference "$codex_skill" "## Work PR Path"
      require_reference "$codex_skill" "## Closure Path"
      require_reference "$codex_skill" 'base/current contract가 `Planned`인 상태'
      require_reference "$codex_skill" 'Pass일 때만 main agent가 actor'
      ;;
    review-from-spec)
      require_reference "$codex_skill" "## Work PR Path"
      require_reference "$codex_skill" "## Closure Path"
      ;;
    pre-pr-check)
      for phase_marker in '`spec`' '`work`' '`closure`' '`execution`'; do
        require_reference "$codex_skill" "$phase_marker"
      done
      ;;
  esac
done

if [ "$failed" -ne 0 ]; then
  echo "agent parity check failed" >&2
  exit 1
fi

echo "agent parity check passed (3 shared roles, 5 shared skills)"
