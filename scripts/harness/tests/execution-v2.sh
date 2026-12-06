#!/usr/bin/env bash

node --input-type=module - "$ROOT_DIR" "$TMP_DIR" <<'JS'
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,mkdirSync,copyFileSync} from 'node:fs';
import {join} from 'node:path';
import {spawnSync} from 'node:child_process';
const [root,temp]=process.argv.slice(2), directory=join(temp,'payload-projection');mkdirSync(directory);
const source=readFileSync(join(root,'scripts/harness/validate-executions.sh'),'utf8');
const bridge=source.slice(source.indexOf('# Private, per-invocation projections.'),source.indexOf('# End private document projections.')+'# End private document projections.'.length);
copyFileSync(join(root,'scripts/harness/document-projections.mjs'),join(directory,'document-projections.mjs'));
const program=join(directory,'probe.sh'), file=join(directory,'record');
writeFileSync(program,`set -euo pipefail\n${source.match(/^DOCUMENT_HELPER=.*$/m)[0]}\nTMP_DIR="$(mktemp -d)"\n${bridge}\n`+String.raw`
# Both calls stream the original payload, including NUL, without another Node.
status=0
document_projection_read "$1" payload '## Preconditions' >"$2" || status=$?
document_projection_read "$1" payload '## Preconditions' >"$3" || status=$?
exit "$status"
`);
for (const [input,expected,status] of [
  ['## Preconditions\n```sh\nhealthy\0Pending\n```\n## Next\nend','healthy\0Pending\n',0],
  ['## Preconditions\npartial\n```sh\nbody\n~~~\n','partial\nbody\n',2],
  ['## Preconditions\n```sh\nunclosed','unclosed\n',2],
  ['## Different\nmissing','',2],
]) {
  writeFileSync(file,input);
  const first=join(directory,'first'),second=join(directory,'second');
  const r=spawnSync('bash',[program,file,first,second],{encoding:'utf8'});
  assert.equal(r.status,status,r.stderr);
  assert.deepEqual(readFileSync(first),Buffer.from(expected));
  assert.deepEqual(readFileSync(second),Buffer.from(expected));
}
console.log('concrete payload projection preserves NUL bytes, partial output and failure status on repeated reads');
JS
passed=$((passed + 1))

EXECUTION_VALIDATOR="$ROOT_DIR/scripts/harness/validate-executions.sh"

commit_execution_fixture() {
  local root="$1" message="$2" timestamp="$3"
  git -C "$root" add -A
  GIT_AUTHOR_DATE="$timestamp" GIT_COMMITTER_DATE="$timestamp" \
    git -C "$root" commit --allow-empty -qm "$message"
}

set_execution_field() {
  local file="$1" key="$2" value="$3"
  node - "$file" "$key" "$value" <<'JS'
const fs = require('fs');
const [file, key, value] = process.argv.slice(2);
const source = fs.readFileSync(file, 'utf8');
const prefix = `${key}: `;
const lines = source.split('\n');
const matches = lines.map((line, index) => line.startsWith(prefix) ? index : -1).filter((index) => index >= 0);
if (matches.length !== 1) process.exit(1);
lines[matches[0]] = `${prefix}${value}`;
fs.writeFileSync(file, lines.join('\n'));
JS
}

set_execution_section() {
  local file="$1" heading="$2" content="$3"
  node - "$file" "$heading" "$content" <<'JS'
const fs = require('fs');
const [file, heading, content] = process.argv.slice(2);
const lines = fs.readFileSync(file, 'utf8').split('\n');
const start = lines.indexOf(heading);
if (start < 0) process.exit(1);
let end = lines.length;
for (let index = start + 1; index < lines.length; index += 1) {
  if (/^##(?:[ \t]+|$)/.test(lines[index])) { end = index; break; }
}
const replacement = [heading, '', ...content.split('\n'), ''];
fs.writeFileSync(file, [...lines.slice(0, start), ...replacement, ...lines.slice(end)].join('\n'));
JS
}

write_approved_execution() {
  local file="$1" execution_id="$2" spec_ref="$3"
  mkdir -p "$(dirname "$file")"
  printf '%s\n' \
    "# Execution: $execution_id" \
    '' \
    'Status: Approved' \
    'Feature slug: `release-safety`' \
    "Execution ID: \`$execution_id\`" \
    "Spec ref: $spec_ref" \
    'Created at: 2026-08-30T00:11:00Z' \
    'Target: staging/release-safety' \
    'Execution scope: Update one isolated staging fixture' \
    'Execution command: deploy-tool apply --target staging --release release-safety' \
    'Command reviewed by: command-reviewer' \
    'Command reviewed at: 2026-08-30T00:12:00Z' \
    'Command review reference: command-review-123; human approval was Pending at review time.' \
    'Execution approval: Approved' \
    'Execution approved by: execution-approver' \
    'Execution approved at: 2026-08-30T00:14:00Z' \
    'Execution approval reference: execution-approval-456' \
    'Approval commit: TODO' \
    'Execution actor: TODO' \
    'Started at: TODO' \
    'Finished at: TODO' \
    'Exit code: TODO' \
    'Result: Pending' \
    'Result reference: TODO' \
    '' \
    '## Intent' \
    '' \
    'Apply the reviewed release to an isolated staging fixture.' \
    '' \
    '## Preconditions' \
    '' \
    '- The fixture plan is current and healthy.' \
    '' \
    '## Rollback Plan' \
    '' \
    '- Restore the prior isolated fixture revision.' \
    '' \
    '## Verification Plan' \
    '' \
    '- Check the fixture health and revision.' \
    '' \
    '## Secret Boundary' \
    '' \
    '- Use synthetic references only and record no secret values.' \
    '' \
    '## Result Summary' \
    '' \
    'Pending until execution.' \
    '' \
    '## Verification Evidence' \
    '' \
    'Pending until execution.' \
    '' \
    '## External-State Impact' \
    '' \
    'Pending until execution.' \
    '' \
    '## Next Action' \
    '' \
    'Pending until execution.' >"$file"
}

make_command_reviewed_prepared() {
  local file="$1" execution_id="$2" spec_ref="$3"
  write_approved_execution "$file" "$execution_id" "$spec_ref"
  set_execution_field "$file" Status Prepared
  set_execution_field "$file" 'Execution approval' Pending
  set_execution_field "$file" 'Execution approved by' TODO
  set_execution_field "$file" 'Execution approved at' TODO
  set_execution_field "$file" 'Execution approval reference' TODO
}

make_terminal_execution() {
  local file="$1" status="$2" approval_commit="$3" spec_ref="$4"
  local execution_id="${5:-deploy-staging}"
  write_approved_execution "$file" "$execution_id" "$spec_ref"
  set_execution_field "$file" Status "$status"
  set_execution_field "$file" 'Approval commit' "$approval_commit"
  set_execution_field "$file" 'Execution actor' release-operator
  set_execution_field "$file" 'Finished at' 2026-08-30T00:17:00Z
  set_execution_field "$file" 'Result reference' result-reference-789
  case "$status" in
    Executed)
      set_execution_field "$file" 'Started at' 2026-08-30T00:16:00Z
      set_execution_field "$file" 'Exit code' 0
      set_execution_field "$file" Result Pass
      ;;
    Failed)
      set_execution_field "$file" 'Started at' 2026-08-30T00:16:00Z
      set_execution_field "$file" 'Exit code' 1
      set_execution_field "$file" Result Fail
      ;;
    Cancelled)
      set_execution_field "$file" 'Started at' N/A
      set_execution_field "$file" 'Exit code' N/A
      set_execution_field "$file" Result 'Not run'
      ;;
  esac
  set_execution_section "$file" '## Result Summary' "The $status fixture reached its terminal result."
  set_execution_section "$file" '## Verification Evidence' "The $status fixture evidence was inspected."
  set_execution_section "$file" '## External-State Impact' 'No external state was changed by this isolated fixture.'
  set_execution_section "$file" '## Next Action' 'No follow-up action is required for the isolated fixture.'
}

write_authority_execution() {
  local file="$1" execution_id="$2" spec_ref="$3"
  write_approved_execution "$file" "$execution_id" "$spec_ref"
  set_execution_field "$file" 'Feature slug' '`place-enrichment-evaluation-authority-format`'
  node - "$file" <<'JS'
const fs = require('fs');
const file = process.argv[2];
const source = fs.readFileSync(file, 'utf8');
const marker = '## Result Summary\n';
if (source.split(marker).length !== 2) process.exit(1);
const authority = '## Evaluation Authority\n\n```json\n{"version":"synthetic-authority.v1"}\n```\n\n';
fs.writeFileSync(file, source.replace(marker, authority + marker));
JS
}

run_execution_validator() {
  local root="$1" base="$2"
  PINPOP_ROOT_DIR="$root" PINPOP_BASE_REF="$base" bash "$EXECUTION_VALIDATOR"
}

prepare_execution_fixture() {
  EXECUTION_ROOT="$TMP_DIR/execution-v2"
  init_repo "$EXECUTION_ROOT"
  git -C "$EXECUTION_ROOT" config core.fileMode true
  mkdir -p "$EXECUTION_ROOT/docs/executions" \
    "$EXECUTION_ROOT/docs/specs/features/release-safety/work-items"
  cp "$ROOT_DIR/docs/executions/README.md" "$ROOT_DIR/docs/executions/execution.template.md" \
    "$EXECUTION_ROOT/docs/executions/"
  printf '%s\n' implementation >"$EXECUTION_ROOT/implementation.txt"
  commit_execution_fixture "$EXECUTION_ROOT" 'implement fixture' 2026-08-30T00:00:00Z
  EXECUTION_IMPLEMENTATION_REF="$(git -C "$EXECUTION_ROOT" rev-parse HEAD)"
  printf '%s\n' \
    '# Spec: Release Safety' \
    '' \
    'Status: Reviewed' \
    'Change class: high-risk' \
    'Approval: Approved' \
    'Approved by: spec-approver' \
    'Approved at: 2026-08-29T23:55:00Z' \
    'Approval reference: spec-approval-123' \
    "Implementation ref: $EXECUTION_IMPLEMENTATION_REF" \
    'Execution approval: Pending' \
    'Review result: Pass' \
    'Reviewed by: spec-reviewer' \
    'Reviewed at: 2026-08-30T00:05:00Z' \
    >"$EXECUTION_ROOT/docs/specs/features/release-safety/spec.md"
  printf '%s\n' \
    '# Review: Release Safety' \
    '' \
    'Status: Complete' \
    'Result: Pass' \
    'Feature slug: `release-safety`' \
    'Change class: high-risk' \
    'Reviewed by: spec-reviewer' \
    'Reviewed at: 2026-08-30T00:05:00Z' \
    "Base ref: $EXECUTION_IMPLEMENTATION_REF" \
    "Implementation ref: $EXECUTION_IMPLEMENTATION_REF" \
    >"$EXECUTION_ROOT/docs/specs/features/release-safety/review.md"
  printf '%s\n' \
    '# Work Item: Release delivery' \
    '' \
    'Status: Merged' \
    'Feature slug: `release-safety`' \
    'Work ID: `release-delivery`' \
    "Merged ref: $EXECUTION_IMPLEMENTATION_REF" \
    >"$EXECUTION_ROOT/docs/specs/features/release-safety/work-items/release-delivery.md"
  printf '%s\n' \
    '# Work Item: Retired delivery' \
    '' \
    'Status: Superseded' \
    'Feature slug: `release-safety`' \
    'Work ID: `retired-delivery`' \
    'Merged ref: TODO' \
    >"$EXECUTION_ROOT/docs/specs/features/release-safety/work-items/retired-delivery.md"
  commit_execution_fixture "$EXECUTION_ROOT" 'review fixture spec' 2026-08-30T00:10:00Z
  EXECUTION_SPEC_REF="$(git -C "$EXECUTION_ROOT" rev-parse HEAD)"
  EXECUTION_RECORD_PATH="docs/executions/release-safety/deploy-staging.md"
  EXECUTION_RECORD="$EXECUTION_ROOT/$EXECUTION_RECORD_PATH"
}

prepare_execution_fixture

# This same reference is preserved by every Prepared/Approved/terminal helper.
# Its historical Pending prose must not stand in for actual approval metadata.
make_command_reviewed_prepared "$EXECUTION_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
expect_pass 'concrete command review permits an embedded historical Pending state' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
cp "$EXECUTION_RECORD" "$TMP_DIR/reference-prepared-record"
set_execution_field "$EXECUTION_RECORD" 'Command review reference' \
  'review-456; ticket status pEnDiNg'
expect_pass 'embedded Pending permission is independent of case and wording' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
set_execution_field "$EXECUTION_RECORD" 'Command review reference' \
  'review-789; 별도 human approval은 Pending이다.'
expect_pass 'historical Korean Pending prose validates in the execution C locale' \
  env LC_ALL=C PINPOP_ROOT_DIR="$EXECUTION_ROOT" PINPOP_BASE_REF="$EXECUTION_SPEC_REF" \
    bash "$EXECUTION_VALIDATOR"
cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
set_execution_field "$EXECUTION_RECORD" 'Command review reference' 'Pending/awaiting'
expect_fail 'full Prepared validation rejects an incomplete reference' \
  'Command review reference must be concrete' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"

# Test lexical variants against the production predicates with a supplied field value.
reference_field_helper="$TMP_DIR/command-review-field-helper.sh"
sed -nE '/^(trim_value|is_placeholder|contains_placeholder_token|has_leading_command_review_pending|require_concrete_field)\(\) \{$/,/^}$/p' \
  "$EXECUTION_VALIDATOR" >"$reference_field_helper"
assert_count 5 '^[_a-z]+\(\) \{$' "$reference_field_helper"
assert_reference_field() (
  local reference="$1"
  export LC_ALL=C
  source "$reference_field_helper"
  field_value() { printf '%s\n' "$reference"; }
  error() { printf '%s\n' "$1" >&2; return 1; }
  require_concrete_field "$EXECUTION_RECORD" 'Command review reference'
)

for bad_reference in '' N/A Pending pEnDiNg '**Pending**' '_Pending_' 'Pending: awaiting approval' \
  'Pending-awaiting-approval' 'Pending/awaiting' '**Pending** awaiting approval' \
  'Pending-review-123' '**pEnDiNg** awaiting approval' \
  'Pending approval' '--' '[]' ' review-123' 'review-123 ' TBD '**TODO**' \
  'review-123; TODO follow-up' 'review-123; tOdO follow-up' \
  'review-123; TBD follow-up' 'review-123; tBd follow-up'; do
  expect_fail "command review rejects incomplete reference [$bad_reference]" \
    'Command review reference must be concrete' assert_reference_field "$bad_reference"
done

reference_identifiers=(
  'review-123; human approval was Pending' 'PendingReview-123'
  'Pending_review-123' '_Pending_review-123'
  '검토완료 review-123; Pending 당시의 상태 설명' 'Pending검토-123'
  '—Pending-review-123'
)
for reference in "${reference_identifiers[@]}"; do
  expect_pass "command review preserves identifier/historical reference [$reference]" \
    assert_reference_field "$reference"
done

# The ASCII leading-token predicate also runs under both installed locales.
assert_reference_pending_status() {
  local reference_locale="$1" expected_status="$2" reference="$3" actual_status=0
  LC_ALL="$reference_locale" bash -c \
    'source "$1"; has_leading_command_review_pending "$2"' \
    guard-fixture "$reference_field_helper" "$reference" || actual_status=$?
  assert_text "$expected_status" "$actual_status"
}
reference_utf8_locale="$(locale -a | awk 'tolower($0) ~ /utf-?8/ && !selected { print; selected = 1 }')"
if [ -z "$reference_utf8_locale" ]; then
  echo 'error: execution reference regression requires an installed UTF-8 locale' >&2
  exit 1
fi
for reference_locale in C "$reference_utf8_locale"; do
  for reference in "${reference_identifiers[@]}" '_Pending_'; do
    expect_pass "ASCII guard preserves non-leading token [$reference] in $reference_locale" \
      assert_reference_pending_status "$reference_locale" 1 "$reference"
  done
  for reference in 'Pending-awaiting-approval' 'Pending/awaiting' \
    '**Pending** awaiting approval' 'Pending-review-123' '**pEnDiNg** awaiting approval' Pending; do
    expect_pass "ASCII guard rejects leading Pending [$reference] in $reference_locale" \
      assert_reference_pending_status "$reference_locale" 0 "$reference"
  done
done
for field in 'Command reviewed by' 'Command reviewed at' 'Command review reference'; do
  set_execution_field "$EXECUTION_RECORD" "$field" TODO
  expect_fail "Prepared rejects a partially populated review: $field" \
    'Prepared command review metadata must be all TODO or all populated' \
    run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
  cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
done
for field in Target 'Execution scope' 'Execution command' 'Command reviewed by'; do
  set_execution_field "$EXECUTION_RECORD" "$field" 'fixture-Pending'
  expect_fail "embedded Pending remains forbidden in $field" "$field must be concrete" \
    run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
  cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
done
for heading in '## Intent' '## Preconditions' '## Rollback Plan' \
  '## Verification Plan' '## Secret Boundary'; do
  set_execution_section "$EXECUTION_RECORD" "$heading" '- Fixture state is Pending.'
  expect_fail "embedded Pending remains forbidden in $heading" \
    "$heading contains TODO, TBD, or Pending placeholder text" \
    run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
  cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
done

# Section token boundaries alone are Unicode L/N/underscore, not a semantic
# completeness check. Grammatical suffixes on TODO/TBD are a documented limit;
# independent command review still rejects actually unfinished execution plans.
section_utf8_locale="$(locale -a | awk 'tolower($0) ~ /^c\.utf-?8$/ && !selected { print; selected = 1 }')"
# Prefer the installed C UTF-8 locale: the unchanged Bash index-flag predicate
# has a separate collation dependency outside this section-only repair.
section_utf8_locale="${section_utf8_locale:-$reference_utf8_locale}"
section_token_helper="$TMP_DIR/section-placeholder-token-helper.sh"
section_concrete_helper="$TMP_DIR/section-concrete-helper.sh"
sed -n '/^contains_section_placeholder_token() {$/,/^}$/p' \
  "$EXECUTION_VALIDATOR" >"$section_token_helper"
sed -n '/^require_concrete_section() {$/,/^}$/p' \
  "$EXECUTION_VALIDATOR" >"$section_concrete_helper"
if [ ! -s "$section_token_helper" ] || [ ! -s "$section_concrete_helper" ]; then
  echo 'error: section boundary regression requires the actual helpers' >&2
  exit 1
fi
assert_section_token_status() {
  local section_locale="$1" expected_status="$2" record="$3" content="$4" actual_status=0
  printf '%s' "$content" | LC_ALL="$section_locale" bash -c \
    'source "$1"; contains_section_placeholder_token "$2"' \
    section-fixture "$section_token_helper" "$record" || actual_status=$?
  assert_text "$expected_status" "$actual_status"
}
assert_section_tool_error() {
  local section_locale="$1" simulated_status="$2"
  LC_ALL="$section_locale" bash -c '
    set -o pipefail
    ROOT_DIR=synthetic-root
    failed=0
    simulated_status="$3"
    error() { failed=1; printf "%s\n" "$1"; }
    concrete_section_payload() { printf "%s\n" "Healthy fixture content."; }
    is_placeholder() { return 1; }
    source "$1"
    source "$2"
    node() {
      case "$simulated_status" in
        runtime) command node -e '\''throw new Error("synthetic section tool runtime failure")'\'' ;;
        syntax) command node -e '\''}'\'' ;;
        malformed) printf '%s' "CLEAN_INVALID" ;;
        trailing) printf "CLEAN\n" ;;
        error-output) printf '%s' "CLEAN"; return 1 ;;
        *) return "$simulated_status" ;;
      esac
    }
    require_concrete_section synthetic-record "## Preconditions"
    [ "$failed" -eq 1 ]
  ' section-error-fixture "$section_token_helper" "$section_concrete_helper" "$simulated_status"
}
assert_section_producer_error() {
  local section_locale="$1" producer_status="$2" partial_output="$3"
  local counter="$TMP_DIR/section-extraction-count"
  rm -f "$counter"
  LC_ALL="$section_locale" bash -c '
    set -o pipefail
    ROOT_DIR=synthetic-root
    failed=0
    counter="$4"
    producer_status="$5"
    partial_output="$6"
    error() {
      case "$1" in
        *"placeholder token scan failed") failed=1 ;;
      esac
    }
    concrete_section_payload() {
      if [ ! -e "$counter" ]; then
        printf "1\n" >"$counter"
        printf "%s\n" "Healthy fixture content."
      else
        printf "2\n" >"$counter"
        printf "%s" "$partial_output"
        return "$producer_status"
      fi
    }
    is_placeholder() { return 1; }
    source "$1"
    source "$2"
    require_concrete_section "$3" "## Preconditions"
    [ "$failed" -eq 1 ] && [ "$(cat "$counter")" = 2 ]
  ' section-producer-fixture "$section_token_helper" "$section_concrete_helper" \
    "$EXECUTION_RECORD" "$counter" "$producer_status" "$partial_output"
}
set_nul_section() {
  set_execution_section "$EXECUTION_RECORD" '## Preconditions' "$1"
  node - "$EXECUTION_RECORD" <<'JS'
const fs = require('node:fs');
const file = process.argv[2];
fs.writeFileSync(file, fs.readFileSync(file, 'utf8').replaceAll('@NUL@', '\0'));
JS
}
section_identifiers=(
  Pending을 Pending이다 PendingReview Pending_review _Pending_
  '검토Pending' 'Pendingé' 'éPending' 'Pending٣' 'ⅣPending' 'Pending９'
  TODOReview TODO가 TBD다 'A_TODO_B' 'TBD_1'
  'The rollback details remain TODO입니다' 'The rollback details remain TBD입니다'
)
section_independent_tokens=(
  Pending pEnDiNg '상태는 Pending.' Pending-review '**Pending**'
  TODO tOdO TBD tBd 'details TODO next' 'details TBD next'
  '(TODO)' 'TBD/next' '🙂Pending🙂' 'Pendinǵ' 'Pending-1' 'TODO·완료'
)
for section_locale in C "$section_utf8_locale"; do
  for content in "${section_identifiers[@]}"; do
    expect_pass "section Unicode boundary preserves lexical non-token [$content] in $section_locale" \
      assert_section_token_status "$section_locale" 3 "$EXECUTION_RECORD" "$content"
  done
  for content in "${section_independent_tokens[@]}"; do
    expect_pass "section Unicode boundary detects independent token [$content] in $section_locale" \
      assert_section_token_status "$section_locale" 0 "$EXECUTION_RECORD" "$content"
  done
  expect_pass "section scanner rejects malformed UTF-8 stdin in $section_locale" \
    assert_section_token_status "$section_locale" 2 "$EXECUTION_RECORD" $'healthy \377 input'
  expect_pass "section scanner rejects an unreadable source in $section_locale" \
    assert_section_token_status "$section_locale" 2 "$TMP_DIR/nonexistent-section-record" 'Healthy content.'
  for simulated_status in 0 1 2 3 9 64 127 255 runtime syntax malformed trailing error-output; do
    expect_pass "concrete section propagates tool exit $simulated_status in $section_locale" \
      assert_section_tool_error "$section_locale" "$simulated_status"
  done
  for producer_status in 3 19; do
    for partial_output in 'Healthy partial content.' 'Partial Pending content.'; do
      expect_pass "section rejects producer $producer_status with [$partial_output] in $section_locale" \
        assert_section_producer_error "$section_locale" "$producer_status" "$partial_output"
    done
  done
  # Keep the existing whole-record collation predicate in C, while exercising
  # both character classifications. The helper matrix above uses full LC_ALL.
  for suffix in Pending을 Pending이다; do
    set_execution_section "$EXECUTION_RECORD" '## Preconditions' \
      "- The healthy fixture records the historical state $suffix."
    expect_pass "concrete historical Korean suffix [$suffix] passes in $section_locale" \
      env LC_ALL= LC_CTYPE="$section_locale" LC_COLLATE=C PINPOP_ROOT_DIR="$EXECUTION_ROOT" PINPOP_BASE_REF="$EXECUTION_SPEC_REF" \
        bash "$EXECUTION_VALIDATOR"
    cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
  done
  for token in TODO TBD Pending; do
    set_execution_section "$EXECUTION_RECORD" '## Preconditions' "- Fixture state is $token."
    expect_fail "concrete section rejects independent $token in $section_locale" \
      '## Preconditions contains TODO, TBD, or Pending placeholder text' \
      env LC_ALL= LC_CTYPE="$section_locale" LC_COLLATE=C PINPOP_ROOT_DIR="$EXECUTION_ROOT" PINPOP_BASE_REF="$EXECUTION_SPEC_REF" \
        bash "$EXECUTION_VALIDATOR"
    cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
  done
  for token in Pending TODO TBD; do
    for content in "Review@NUL@$token." "$token@NUL@Review" "Review@NUL@$token@NUL@Review"; do
      set_nul_section "- Fixture state is $content"
      expect_fail "concrete section preserves NUL boundaries [$content] in $section_locale" \
        '## Preconditions contains TODO, TBD, or Pending placeholder text' \
        env LC_ALL= LC_CTYPE="$section_locale" LC_COLLATE=C PINPOP_ROOT_DIR="$EXECUTION_ROOT" PINPOP_BASE_REF="$EXECUTION_SPEC_REF" \
          bash "$EXECUTION_VALIDATOR"
      cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
    done
  done
  set_nul_section '- Healthy Pen@NUL@ding context.'
  expect_pass "concrete section does not join NUL-separated token letters in $section_locale" \
    env LC_ALL= LC_CTYPE="$section_locale" LC_COLLATE=C PINPOP_ROOT_DIR="$EXECUTION_ROOT" PINPOP_BASE_REF="$EXECUTION_SPEC_REF" \
      bash "$EXECUTION_VALIDATOR"
  cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
  set_execution_section "$EXECUTION_RECORD" '## Preconditions' \
    $'- The fixture plan is healthy.\n- [x] _Pending_'
  expect_fail "non-independent token does not bypass placeholder-only entry in $section_locale" \
    '## Preconditions contains a placeholder-only entry' \
    env LC_ALL= LC_CTYPE="$section_locale" LC_COLLATE=C PINPOP_ROOT_DIR="$EXECUTION_ROOT" PINPOP_BASE_REF="$EXECUTION_SPEC_REF" \
      bash "$EXECUTION_VALIDATOR"
  cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
  node - "$EXECUTION_RECORD" <<'JS'
const fs = require('node:fs');
const file = process.argv[2];
fs.appendFileSync(file, Buffer.from([0xff]));
JS
  expect_pass "section scanner rejects malformed original UTF-8 bytes in $section_locale" \
    assert_section_token_status "$section_locale" 2 "$EXECUTION_RECORD" 'Healthy content.'
  expect_fail "concrete section rejects replacement-decoded original bytes in $section_locale" \
    'placeholder token scan failed' \
    env LC_ALL= LC_CTYPE="$section_locale" LC_COLLATE=C PINPOP_ROOT_DIR="$EXECUTION_ROOT" PINPOP_BASE_REF="$EXECUTION_SPEC_REF" \
      bash "$EXECUTION_VALIDATOR"
  cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
done
set_execution_field "$EXECUTION_RECORD" 'Command reviewed at' 2026-02-30T00:12:00Z
expect_fail 'historical Pending does not permit an invalid review timestamp' \
  'Command reviewed at must be a timezone-aware ISO 8601 timestamp' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
set_execution_field "$EXECUTION_RECORD" 'Command reviewed at' 2026-08-30T00:10:00Z
expect_fail 'historical Pending does not permit review before record creation' \
  'Created at must not be later than Command reviewed at' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"
set_execution_field "$EXECUTION_RECORD" 'Spec ref' "$EXECUTION_IMPLEMENTATION_REF"
expect_fail 'historical Pending does not permit a missing reviewed spec snapshot' \
  'Spec ref does not contain' run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
cp "$TMP_DIR/reference-prepared-record" "$EXECUTION_RECORD"

# The new evaluation namespace accepts one real H2 and preserves its exact
# command-reviewed JSON section through approval and the terminal transition.
AUTHORITY_ROOT="$TMP_DIR/execution-authority-format"
git clone -q --shared "$EXECUTION_ROOT" "$AUTHORITY_ROOT"
configure_fixture_git_identity "$AUTHORITY_ROOT"
AUTHORITY_SLUG='place-enrichment-evaluation-authority-format'
AUTHORITY_SPEC_DIR="$AUTHORITY_ROOT/docs/specs/features/$AUTHORITY_SLUG"
mkdir -p "$AUTHORITY_SPEC_DIR/work-items"
cp "$EXECUTION_ROOT/docs/specs/features/release-safety/spec.md" "$AUTHORITY_SPEC_DIR/spec.md"
sed "s/Feature slug: \`release-safety\`/Feature slug: \`$AUTHORITY_SLUG\`/" \
  "$EXECUTION_ROOT/docs/specs/features/release-safety/review.md" >"$AUTHORITY_SPEC_DIR/review.md"
sed "s/Feature slug: \`release-safety\`/Feature slug: \`$AUTHORITY_SLUG\`/" \
  "$EXECUTION_ROOT/docs/specs/features/release-safety/work-items/release-delivery.md" \
  >"$AUTHORITY_SPEC_DIR/work-items/release-delivery.md"
commit_execution_fixture "$AUTHORITY_ROOT" 'review authority format fixture' 2026-08-30T00:10:30Z
AUTHORITY_SPEC_REF="$(git -C "$AUTHORITY_ROOT" rev-parse HEAD)"
AUTHORITY_PATH="docs/executions/$AUTHORITY_SLUG/pilot-fixture.md"
AUTHORITY_RECORD="$AUTHORITY_ROOT/$AUTHORITY_PATH"
write_authority_execution "$AUTHORITY_RECORD" pilot-fixture "$AUTHORITY_SPEC_REF"
set_execution_field "$AUTHORITY_RECORD" Status Prepared
set_execution_field "$AUTHORITY_RECORD" 'Execution approval' Pending
set_execution_field "$AUTHORITY_RECORD" 'Execution approved by' TODO
set_execution_field "$AUTHORITY_RECORD" 'Execution approved at' TODO
set_execution_field "$AUTHORITY_RECORD" 'Execution approval reference' TODO
expect_pass 'new authority namespace accepts a canonical Prepared JSON section' \
  run_execution_validator "$AUTHORITY_ROOT" "$AUTHORITY_SPEC_REF"
cp "$AUTHORITY_RECORD" "$TMP_DIR/authority-prepared-record"
node - "$AUTHORITY_RECORD" <<'JS'
const fs = require('fs');
const file = process.argv[2];
fs.writeFileSync(file, fs.readFileSync(file, 'utf8').replace(
  '## Evaluation Authority\n\n```json', '## Evaluation Authority\n```json'));
JS
expect_pass 'new authority namespace accepts JSON directly below the heading' \
  run_execution_validator "$AUTHORITY_ROOT" "$AUTHORITY_SPEC_REF"
cp "$TMP_DIR/authority-prepared-record" "$AUTHORITY_RECORD"
set_execution_section "$AUTHORITY_RECORD" '## Preconditions' \
  $'- The fixture plan is current and healthy.\n\n```md\n## Evaluation Authority\n```'
expect_pass 'heading-like examples inside fenced prose do not duplicate authority' \
  run_execution_validator "$AUTHORITY_ROOT" "$AUTHORITY_SPEC_REF"
cp "$TMP_DIR/authority-prepared-record" "$AUTHORITY_RECORD"
sed 's/^## Evaluation Authority$/    ## Evaluation Authority/' \
  "$TMP_DIR/authority-prepared-record" >"$AUTHORITY_RECORD"
expect_fail 'new authority namespace rejects an indented pseudo-heading' \
  'headings must match the canonical set' run_execution_validator "$AUTHORITY_ROOT" "$AUTHORITY_SPEC_REF"
cp "$TMP_DIR/authority-prepared-record" "$AUTHORITY_RECORD"
set_execution_section "$AUTHORITY_RECORD" '## Evaluation Authority' \
  $'```json\n{"version":"synthetic-authority.v1"}'
expect_fail 'new authority namespace rejects an incomplete JSON fence' \
  'Evaluation Authority must be one complete JSON object fence' \
  run_execution_validator "$AUTHORITY_ROOT" "$AUTHORITY_SPEC_REF"
cp "$TMP_DIR/authority-prepared-record" "$AUTHORITY_RECORD"
node - "$AUTHORITY_RECORD" <<'JS'
const fs = require('fs');
const file = process.argv[2];
const source = fs.readFileSync(file, 'utf8');
fs.writeFileSync(file, source.replace('## Evaluation Authority\n',
  '## Evaluation Authority\n\n## Evaluation Authority\n'));
JS
expect_fail 'new authority namespace rejects duplicate authority headings' \
  'headings must match the canonical set' run_execution_validator "$AUTHORITY_ROOT" "$AUTHORITY_SPEC_REF"
cp "$TMP_DIR/authority-prepared-record" "$AUTHORITY_RECORD"
commit_execution_fixture "$AUTHORITY_ROOT" 'record authority Prepared' 2026-08-30T00:13:00Z
AUTHORITY_PREPARED_REF="$(git -C "$AUTHORITY_ROOT" rev-parse HEAD)"
write_authority_execution "$AUTHORITY_RECORD" pilot-fixture "$AUTHORITY_SPEC_REF"
expect_pass 'new authority Prepared advances unchanged to Approved' \
  run_execution_validator "$AUTHORITY_ROOT" "$AUTHORITY_PREPARED_REF"
cp "$AUTHORITY_RECORD" "$TMP_DIR/authority-approved-record"
set_execution_section "$AUTHORITY_RECORD" '## Evaluation Authority' \
  $'```json\n{"version":"changed-authority.v1"}\n```'
expect_pass 'ordinary Approved validates current authority without historical comparison' \
  run_execution_validator "$AUTHORITY_ROOT" "$AUTHORITY_PREPARED_REF"
cp "$TMP_DIR/authority-approved-record" "$AUTHORITY_RECORD"
commit_execution_fixture "$AUTHORITY_ROOT" 'approve authority fixture' 2026-08-30T00:15:00Z
AUTHORITY_APPROVAL_REF="$(git -C "$AUTHORITY_ROOT" rev-parse HEAD)"
make_terminal_execution "$AUTHORITY_RECORD" Executed "$AUTHORITY_APPROVAL_REF" "$AUTHORITY_SPEC_REF" pilot-fixture
set_execution_field "$AUTHORITY_RECORD" 'Feature slug' "\`$AUTHORITY_SLUG\`"
node - "$AUTHORITY_RECORD" "$TMP_DIR/authority-approved-record" <<'JS'
const fs = require('fs');
const [file, approved] = process.argv.slice(2);
const source = fs.readFileSync(file, 'utf8');
const snapshot = fs.readFileSync(approved, 'utf8');
const authority = snapshot.match(/## Evaluation Authority\n[\s\S]*?(?=## Result Summary\n)/);
if (!authority) process.exit(1);
fs.writeFileSync(file, source.replace('## Result Summary\n', authority[0] + '## Result Summary\n'));
JS
expect_pass 'new authority Approved advances unchanged to terminal' \
  run_execution_validator "$AUTHORITY_ROOT" "$AUTHORITY_APPROVAL_REF"
cp "$AUTHORITY_RECORD" "$TMP_DIR/authority-terminal-record"
set_execution_section "$AUTHORITY_RECORD" '## Evaluation Authority' \
  $'```json\n{"version":"changed-authority.v1"}\n```'
expect_fail 'terminal transition rejects authority drift after approval' \
  'approved section changed after merge: ## Evaluation Authority' \
  run_execution_validator "$AUTHORITY_ROOT" "$AUTHORITY_APPROVAL_REF"
cp "$TMP_DIR/authority-terminal-record" "$AUTHORITY_RECORD"

EXECUTION_CONTROL_ROOT="$TMP_DIR/execution-template-shadow"
git clone -q --shared "$EXECUTION_ROOT" "$EXECUTION_CONTROL_ROOT"
configure_fixture_git_identity "$EXECUTION_CONTROL_ROOT"
EXECUTION_CONTROL_BASE="$(git -C "$EXECUTION_CONTROL_ROOT" rev-parse HEAD)"
node - "$EXECUTION_CONTROL_ROOT/docs/executions/execution.template.md" <<'JS'
const fs = require('fs');
const path = process.argv[2];
const source = fs.readFileSync(path, 'utf8');
fs.writeFileSync(path, source.replace(/^# Execution: .*$/m, '# Broken execution template'));
JS
git -C "$EXECUTION_CONTROL_ROOT" add docs/executions/execution.template.md
git -C "$EXECUTION_CONTROL_ROOT" commit -qm "commit malformed execution template"
git -C "$EXECUTION_CONTROL_ROOT" show \
  "$EXECUTION_CONTROL_BASE:docs/executions/execution.template.md" \
  >"$EXECUTION_CONTROL_ROOT/docs/executions/execution.template.md"
git -C "$EXECUTION_CONTROL_ROOT" add docs/executions/execution.template.md
expect_fail "committed malformed execution template cannot hide behind staged valid bytes" \
  "docs/executions/execution.template.md: committed or staged semantic control" \
  run_execution_validator "$EXECUTION_CONTROL_ROOT" "$EXECUTION_CONTROL_BASE"

EXECUTION_DELETE_ROOT="$TMP_DIR/execution-staged-delete-shadow"
git clone -q --shared "$EXECUTION_ROOT" "$EXECUTION_DELETE_ROOT"
configure_fixture_git_identity "$EXECUTION_DELETE_ROOT"
EXECUTION_DELETE_BASE="$(git -C "$EXECUTION_DELETE_ROOT" rev-parse HEAD)"
EXECUTION_DELETE_PATH="docs/executions/shadow-feature/shadow-run.md"
EXECUTION_DELETE_NONCANONICAL="docs/executions/shadow-feature/evil.txt"
mkdir -p "$EXECUTION_DELETE_ROOT/$(dirname "$EXECUTION_DELETE_PATH")"
printf '%s\n' '# Malformed new execution' 'Status: Bogus' \
  >"$EXECUTION_DELETE_ROOT/$EXECUTION_DELETE_PATH"
printf '%s\n' 'noncanonical' >"$EXECUTION_DELETE_ROOT/$EXECUTION_DELETE_NONCANONICAL"
git -C "$EXECUTION_DELETE_ROOT" add \
  "$EXECUTION_DELETE_PATH" "$EXECUTION_DELETE_NONCANONICAL"
git -C "$EXECUTION_DELETE_ROOT" commit -qm "commit malformed new execution record"
git -C "$EXECUTION_DELETE_ROOT" rm -q \
  "$EXECUTION_DELETE_PATH" "$EXECUTION_DELETE_NONCANONICAL"
assert_staged_deleted_execution_sources_rejected() {
  local output
  if output="$(run_execution_validator "$EXECUTION_DELETE_ROOT" "$EXECUTION_DELETE_BASE" 2>&1)"; then
    return 1
  fi
  grep -Fq "$EXECUTION_DELETE_PATH: committed or staged execution content" <<<"$output" \
    && grep -Fq "$EXECUTION_DELETE_NONCANONICAL: non-canonical execution tree entry" <<<"$output"
}
expect_pass "committed malformed or noncanonical execution sources cannot hide behind staged deletion" \
  assert_staged_deleted_execution_sources_rejected

make_command_reviewed_prepared "$EXECUTION_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
expect_pass "complete command-reviewed Prepared execution validates" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
cp "$EXECUTION_RECORD" "$TMP_DIR/prepared-execution-record"
set_execution_field "$EXECUTION_RECORD" 'Exit code' Unknown
expect_fail "Prepared rejects Unknown in result placeholders" "requires Exit code: TODO" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
cp "$TMP_DIR/prepared-execution-record" "$EXECUTION_RECORD"
set_execution_field "$EXECUTION_RECORD" 'Execution command' \
  'deploy-tool apply --target production --release release-safety'
git -C "$EXECUTION_ROOT" add "$EXECUTION_RECORD_PATH"
cp "$TMP_DIR/prepared-execution-record" "$EXECUTION_RECORD"
expect_fail "new Prepared staged mutation cannot hide behind valid worktree bytes" \
  "staged execution content must match its worktree snapshot" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
git -C "$EXECUTION_ROOT" update-index --force-remove "$EXECUTION_RECORD_PATH"

write_approved_execution "$EXECUTION_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
expect_pass "ordinary Approved validates without any Prepared history" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"

# Current approval checks apply even when no Prepared snapshot exists anywhere.
cp "$EXECUTION_RECORD" "$TMP_DIR/direct-approved-record"
while IFS='|' read -r key value diagnostic; do
  cp "$TMP_DIR/direct-approved-record" "$EXECUTION_RECORD"
  set_execution_field "$EXECUTION_RECORD" "$key" "$value"
  expect_fail "direct Approved rejects invalid current $key" "$diagnostic" \
    run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
done <<'CASES'
Command reviewed by|TODO|Command reviewed by must be concrete
Command reviewed at|not-a-timestamp|Command reviewed at must be a timezone-aware ISO 8601 timestamp
Command review reference|TODO|Command review reference must be concrete
Execution approved by|TODO|Execution approved by must be concrete
Execution approval reference|TODO|Execution approval reference must be concrete
Execution approved by|COMMAND-REVIEWER|command reviewer must differ from execution approver
Created at|2026-08-30T00:13:00Z|Created at must not be later than Command reviewed at
Spec ref|missing-spec-ref|Spec ref must be a full 40-character commit SHA
Exit code|0|requires Exit code: TODO
CASES
cp "$TMP_DIR/direct-approved-record" "$EXECUTION_RECORD"
chmod +x "$EXECUTION_RECORD"
expect_fail 'direct Approved rejects executable worktree mode' 'execution records must not be executable' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
chmod -x "$EXECUTION_RECORD"
mv "$EXECUTION_RECORD" "$TMP_DIR/direct-approved-target"
ln -s "$TMP_DIR/direct-approved-target" "$EXECUTION_RECORD"
expect_fail 'direct Approved rejects a symbolic link' 'must not contain symbolic links' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_SPEC_REF"
rm "$EXECUTION_RECORD"
mv "$TMP_DIR/direct-approved-target" "$EXECUTION_RECORD"

UNREVIEWED_ROOT="$TMP_DIR/execution-unreviewed-base"
git clone -q --shared "$EXECUTION_ROOT" "$UNREVIEWED_ROOT"
configure_fixture_git_identity "$UNREVIEWED_ROOT"
UNREVIEWED_RECORD="$UNREVIEWED_ROOT/$EXECUTION_RECORD_PATH"
make_command_reviewed_prepared "$UNREVIEWED_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
for field in 'Command reviewed by' 'Command reviewed at' 'Command review reference'; do
  set_execution_field "$UNREVIEWED_RECORD" "$field" TODO
done
commit_execution_fixture "$UNREVIEWED_ROOT" 'record unreviewed Prepared' 2026-08-30T00:13:00Z
UNREVIEWED_BASE="$(git -C "$UNREVIEWED_ROOT" rev-parse HEAD)"
write_approved_execution "$UNREVIEWED_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
expect_pass 'ordinary Approved validates over an unreviewed Prepared base' \
  run_execution_validator "$UNREVIEWED_ROOT" "$UNREVIEWED_BASE"

SIDE_REVIEW_ROOT="$TMP_DIR/execution-side-review"
git clone -q --shared "$EXECUTION_ROOT" "$SIDE_REVIEW_ROOT"
configure_fixture_git_identity "$SIDE_REVIEW_ROOT"
SIDE_REVIEW_RECORD="$SIDE_REVIEW_ROOT/$EXECUTION_RECORD_PATH"
git -C "$SIDE_REVIEW_ROOT" checkout -qb side-review
make_command_reviewed_prepared "$SIDE_REVIEW_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
commit_execution_fixture "$SIDE_REVIEW_ROOT" 'review on an unmerged side branch' 2026-08-30T00:13:00Z
git -C "$SIDE_REVIEW_ROOT" checkout -qb mainline "$EXECUTION_SPEC_REF"
write_approved_execution "$SIDE_REVIEW_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
expect_pass 'ordinary Approved does not depend on a side-branch Prepared commit' \
  run_execution_validator "$SIDE_REVIEW_ROOT" "$EXECUTION_SPEC_REF"

make_command_reviewed_prepared "$EXECUTION_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
commit_execution_fixture "$EXECUTION_ROOT" 'record command-reviewed Prepared' 2026-08-30T00:13:00Z
EXECUTION_PREPARED_REF="$(git -C "$EXECUTION_ROOT" rev-parse HEAD)"

RESET_ROOT="$TMP_DIR/execution-review-reset"
git clone -q --shared "$EXECUTION_ROOT" "$RESET_ROOT"
configure_fixture_git_identity "$RESET_ROOT"
RESET_RECORD="$RESET_ROOT/$EXECUTION_RECORD_PATH"
set_execution_field "$RESET_RECORD" 'Execution scope' 'Update the replacement isolated staging fixture'
expect_fail 'current Prepared still rejects drift without a review reset' \
  'command-reviewed Prepared snapshot changed: Execution scope' \
  run_execution_validator "$RESET_ROOT" "$EXECUTION_PREPARED_REF"
for field in 'Command reviewed by' 'Command reviewed at' 'Command review reference'; do
  set_execution_field "$RESET_RECORD" "$field" TODO
done
expect_pass 'current Prepared permits an explicit review reset before renewal' \
  run_execution_validator "$RESET_ROOT" "$EXECUTION_PREPARED_REF"
commit_execution_fixture "$RESET_ROOT" 'reset review after scope change' 2026-08-30T00:13:10Z
set_execution_field "$RESET_RECORD" 'Command reviewed by' replacement-reviewer
set_execution_field "$RESET_RECORD" 'Command reviewed at' 2026-08-30T00:13:20Z
set_execution_field "$RESET_RECORD" 'Command review reference' replacement-review-reference
commit_execution_fixture "$RESET_ROOT" 'record renewed review' 2026-08-30T00:13:30Z
expect_pass 'current Prepared permits a fresh review after a committed reset' \
  run_execution_validator "$RESET_ROOT" "$EXECUTION_PREPARED_REF"
set_execution_field "$RESET_RECORD" Status Approved
set_execution_field "$RESET_RECORD" 'Execution approval' Approved
set_execution_field "$RESET_RECORD" 'Execution approved by' execution-approver
set_execution_field "$RESET_RECORD" 'Execution approved at' 2026-08-30T00:14:00Z
set_execution_field "$RESET_RECORD" 'Execution approval reference' renewed-execution-approval
commit_execution_fixture "$RESET_ROOT" 'approve renewed snapshot' 2026-08-30T00:15:00Z
expect_pass 'ordinary Approved validates reset and renewed review in the same PR' \
  run_execution_validator "$RESET_ROOT" "$EXECUTION_SPEC_REF"
expect_pass 'ordinary Approved validates renewal over the earlier reviewed Prepared base' \
  run_execution_validator "$RESET_ROOT" "$EXECUTION_PREPARED_REF"

# The historical profile marker is sufficient for this guard: stripping every
# pilot field and section must fail even when the entire current ordinary record
# and its Reviewed spec are otherwise valid. Full pilot authority is tested below
# by the existing paid-pilot fixtures.
PROFILE_ROOT="$TMP_DIR/execution-profile-transition"
git clone -q --shared "$EXECUTION_ROOT" "$PROFILE_ROOT"
configure_fixture_git_identity "$PROFILE_ROOT"
PROFILE_RECORD="$PROFILE_ROOT/$EXECUTION_RECORD_PATH"
node - "$PROFILE_RECORD" "$EXECUTION_SPEC_REF" <<'JS'
const fs = require('fs');
const [file, ref] = process.argv.slice(2);
const source = fs.readFileSync(file, 'utf8');
fs.writeFileSync(file, source.replace('Status: Prepared\n',
  `Status: Prepared\nExecution profile: Paid work pilot\nWork ID: release-delivery\nWork base ref: ${ref}\nCandidate ref: ${ref}\n`)
  + '\n## Pilot Contract\n\n```json\n{"version":1}\n```\n');
JS
commit_execution_fixture "$PROFILE_ROOT" 'record historical Paid profile' 2026-08-30T00:13:10Z
PROFILE_BASE="$(git -C "$PROFILE_ROOT" rev-parse HEAD)"
cp "$PROFILE_RECORD" "$TMP_DIR/profile-prepared-record"
write_approved_execution "$PROFILE_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
expect_fail 'Paid Prepared cannot become ordinary Approved by removing all pilot metadata and contract' \
  'Paid work pilot Execution profile must match the base snapshot' \
  run_execution_validator "$PROFILE_ROOT" "$PROFILE_BASE"
# The same current bytes pass without a Paid base (not a schema/spec false positive).
cp "$PROFILE_RECORD" "$UNREVIEWED_RECORD"
expect_pass 'stripped current snapshot is otherwise a valid ordinary Approved record' \
  run_execution_validator "$UNREVIEWED_ROOT" "$UNREVIEWED_BASE"
cp "$TMP_DIR/profile-prepared-record" "$PROFILE_RECORD"
git -C "$PROFILE_ROOT" checkout -q -b ordinary-base "$EXECUTION_PREPARED_REF"
cp "$TMP_DIR/profile-prepared-record" "$PROFILE_RECORD"
expect_fail 'ordinary Prepared cannot change to the Paid profile' \
  'Paid work pilot Execution profile must match the base snapshot' \
  run_execution_validator "$PROFILE_ROOT" "$EXECUTION_PREPARED_REF"

mv "$EXECUTION_RECORD" "$TMP_DIR/deleted-prepared-record"
expect_fail "merged Prepared execution cannot be deleted" "cannot be deleted or renamed" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
mv "$TMP_DIR/deleted-prepared-record" "$EXECUTION_RECORD"

make_terminal_execution "$EXECUTION_RECORD" Cancelled "$EXECUTION_PREPARED_REF" "$EXECUTION_SPEC_REF"
expect_fail "ordinary Prepared execution cannot directly cancel without approval" \
  "invalid transition from Prepared to Cancelled" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
make_command_reviewed_prepared "$EXECUTION_RECORD" deploy-staging "$EXECUTION_SPEC_REF"

NEW_COMMITTED_SHADOW_ROOT="$TMP_DIR/execution-new-committed-shadow"
git clone -q --shared "$EXECUTION_ROOT" "$NEW_COMMITTED_SHADOW_ROOT"
configure_fixture_git_identity "$NEW_COMMITTED_SHADOW_ROOT"
NEW_COMMITTED_SHADOW_RECORD="$NEW_COMMITTED_SHADOW_ROOT/$EXECUTION_RECORD_PATH"
node - "$NEW_COMMITTED_SHADOW_RECORD" <<'JS'
const fs = require('fs');
const file = process.argv[2];
const source = fs.readFileSync(file, 'utf8');
fs.writeFileSync(file, source.replace(/^# Execution: deploy-staging$/m, '# Execution: wrong-title'));
JS
commit_execution_fixture "$NEW_COMMITTED_SHADOW_ROOT" \
  'commit malformed new Prepared record' 2026-08-30T00:13:10Z
git -C "$NEW_COMMITTED_SHADOW_ROOT" show \
  "$EXECUTION_PREPARED_REF:$EXECUTION_RECORD_PATH" >"$NEW_COMMITTED_SHADOW_RECORD"
git -C "$NEW_COMMITTED_SHADOW_ROOT" add "$EXECUTION_RECORD_PATH"
expect_fail "new committed malformed record cannot hide behind a staged valid snapshot" \
  "committed execution content must match its HEAD, index and worktree snapshots" \
  run_execution_validator "$NEW_COMMITTED_SHADOW_ROOT" "$EXECUTION_SPEC_REF"

write_approved_execution "$EXECUTION_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
expect_pass "committed command-reviewed Prepared advances unchanged to Approved" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
cp "$EXECUTION_RECORD" "$TMP_DIR/approved-execution-record"

set_execution_field "$EXECUTION_RECORD" 'Command review reference' 'changed-review; approval was Pending'
expect_pass 'ordinary Approved validates its current concrete review reference' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
cp "$TMP_DIR/approved-execution-record" "$EXECUTION_RECORD"
for actor in command-reviewer COMMAND-REVIEWER; do
  set_execution_field "$EXECUTION_RECORD" 'Execution approved by' "$actor"
  expect_fail "historical Pending retains reviewer/approver separation: $actor" \
    'command reviewer must differ from execution approver' \
    run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
done
cp "$TMP_DIR/approved-execution-record" "$EXECUTION_RECORD"
set_execution_field "$EXECUTION_RECORD" 'Execution approval' Pending
expect_fail 'historical Pending cannot authorize an actually unapproved record' \
  'Approved requires Execution approval: Approved' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
cp "$TMP_DIR/approved-execution-record" "$EXECUTION_RECORD"
set_execution_field "$EXECUTION_RECORD" 'Execution approval reference' 'approval-123; Pending'
expect_fail 'execution approval reference keeps strict Pending rejection' \
  'Execution approval reference must be concrete' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
cp "$TMP_DIR/approved-execution-record" "$EXECUTION_RECORD"
set_execution_field "$EXECUTION_RECORD" 'Execution approved at' 2026-08-30T00:11:00Z
expect_fail 'historical Pending retains review before approval ordering' \
  'Command reviewed at must not be later than Execution approved at' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
set_execution_field "$EXECUTION_RECORD" 'Execution approved at' 2026-08-30T00:12:00Z
expect_pass 'ordinary Approved ignores Prepared commit time while retaining current timestamp ordering' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
cp "$TMP_DIR/approved-execution-record" "$EXECUTION_RECORD"
set_execution_section "$EXECUTION_RECORD" '## Result Summary' 'Completed without an execution.'
expect_fail 'Approved retains canonical pending result sections' \
  'to contain exactly: Pending until execution.' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
cp "$TMP_DIR/approved-execution-record" "$EXECUTION_RECORD"

set_execution_field "$EXECUTION_RECORD" 'Execution command' \
  'deploy-tool apply --target production --release release-safety'
expect_pass "ordinary Approved validates its current command without historical comparison" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
cp "$TMP_DIR/approved-execution-record" "$EXECUTION_RECORD"
set_execution_section "$EXECUTION_RECORD" '## Rollback Plan' '- Restore the replacement isolated revision.'
expect_pass "ordinary Approved validates its current rollback without historical comparison" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
cp "$TMP_DIR/approved-execution-record" "$EXECUTION_RECORD"

set_execution_field "$EXECUTION_RECORD" 'Exit code' Unknown
expect_fail "Approved rejects Unknown in result placeholders" "requires Exit code: TODO" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_PREPARED_REF"
cp "$TMP_DIR/approved-execution-record" "$EXECUTION_RECORD"

commit_execution_fixture "$EXECUTION_ROOT" 'approve execution' 2026-08-30T00:15:00Z
EXECUTION_APPROVAL_REF="$(git -C "$EXECUTION_ROOT" rev-parse HEAD)"
set_execution_field "$EXECUTION_RECORD" 'Execution command' \
  'deploy-tool apply --target production --release release-safety'
git -C "$EXECUTION_ROOT" add "$EXECUTION_RECORD_PATH"
cp "$TMP_DIR/approved-execution-record" "$EXECUTION_RECORD"
expect_fail "Approved staged mutation cannot hide behind base-looking worktree bytes" \
  "merged Approved record cannot be modified" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVAL_REF"
git -C "$EXECUTION_ROOT" add "$EXECUTION_RECORD_PATH"

APPROVED_SHADOW_ROOT="$TMP_DIR/execution-approved-shadow"
git clone -q --shared "$EXECUTION_ROOT" "$APPROVED_SHADOW_ROOT"
configure_fixture_git_identity "$APPROVED_SHADOW_ROOT"
APPROVED_SHADOW_RECORD="$APPROVED_SHADOW_ROOT/$EXECUTION_RECORD_PATH"
set_execution_field "$APPROVED_SHADOW_RECORD" 'Execution command' \
  'deploy-tool apply --target production --release release-safety'
commit_execution_fixture "$APPROVED_SHADOW_ROOT" 'commit hidden Approved mutation' 2026-08-30T00:15:10Z
git -C "$APPROVED_SHADOW_ROOT" show \
  "$EXECUTION_APPROVAL_REF:$EXECUTION_RECORD_PATH" >"$APPROVED_SHADOW_RECORD"
git -C "$APPROVED_SHADOW_ROOT" add "$EXECUTION_RECORD_PATH"
expect_fail "Approved committed mutation cannot hide behind a staged base snapshot" \
  "merged Approved record cannot be modified" \
  run_execution_validator "$APPROVED_SHADOW_ROOT" "$EXECUTION_APPROVAL_REF"

git -C "$EXECUTION_ROOT" update-ref refs/remotes/origin/develop "$EXECUTION_APPROVAL_REF"
# If the gate ever executes its printed command, this isolated sentinel records it.
DISPATCH_BIN="$TMP_DIR/execution-dispatch-bin"
DISPATCH_LOG="$TMP_DIR/execution-dispatch.log"
mkdir -p "$DISPATCH_BIN"
cat >"$DISPATCH_BIN/deploy-tool" <<'SH'
#!/usr/bin/env bash
printf '%s\n' unexpected-dispatch >>"${PINPOP_SYNTHETIC_DISPATCH_LOG:?}"
SH
chmod +x "$DISPATCH_BIN/deploy-tool"
assert_output_only_merged_gate() {
  local root="$1" count="$2" output
  output="$(env PATH="$DISPATCH_BIN:$PATH" PINPOP_SYNTHETIC_DISPATCH_LOG="$DISPATCH_LOG" \
    PINPOP_ROOT_DIR="$root" bash "$EXECUTION_VALIDATOR" \
    --require-merged-approved "$EXECUTION_RECORD_PATH")" || return 1
  assert_text "$(printf '%s\n' 'merged approval gate passed' \
    'approved execution command: deploy-tool apply --target staging --release release-safety' \
    "execution validation passed ($count records)")" \
    "$(printf '%s\n' "$output" | grep -E '^(merged approval gate passed|approved execution command:|execution validation passed)')" \
    || return 1
  [ ! -e "$DISPATCH_LOG" ]
}
expect_pass 'merged Approved gate prints exact command without dispatch at clean trusted HEAD' \
  assert_output_only_merged_gate "$EXECUTION_ROOT" 1

for history in approved-only reviewed-prepared; do
  for strategy in squash no-ff; do
    TOPOLOGY_ROOT="$TMP_DIR/execution-$history-$strategy"
    git clone -q --shared "$EXECUTION_ROOT" "$TOPOLOGY_ROOT"
    configure_fixture_git_identity "$TOPOLOGY_ROOT"
    git -C "$TOPOLOGY_ROOT" checkout -qb topology-base "$EXECUTION_SPEC_REF"
    git -C "$TOPOLOGY_ROOT" checkout -qb execution-pr
    TOPOLOGY_RECORD="$TOPOLOGY_ROOT/$EXECUTION_RECORD_PATH"
    if [ "$history" = reviewed-prepared ]; then
      make_command_reviewed_prepared "$TOPOLOGY_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
      commit_execution_fixture "$TOPOLOGY_ROOT" 'review Prepared on PR branch' 2026-08-30T00:13:00Z
    fi
    write_approved_execution "$TOPOLOGY_RECORD" deploy-staging "$EXECUTION_SPEC_REF"
    commit_execution_fixture "$TOPOLOGY_ROOT" 'approve current snapshot' 2026-08-30T00:15:00Z
    TOPOLOGY_BLOB="$(git -C "$TOPOLOGY_ROOT" rev-parse "HEAD:$EXECUTION_RECORD_PATH")"
    expect_pass "$history/$strategy: Approved PR head validates" \
      run_execution_validator "$TOPOLOGY_ROOT" "$EXECUTION_SPEC_REF"
    git -C "$TOPOLOGY_ROOT" checkout -q topology-base
    if [ "$strategy" = squash ]; then
      git -C "$TOPOLOGY_ROOT" merge --squash -q execution-pr
      commit_execution_fixture "$TOPOLOGY_ROOT" 'squash approved execution PR' 2026-08-30T00:15:30Z
    else
      GIT_AUTHOR_DATE=2026-08-30T00:15:30Z GIT_COMMITTER_DATE=2026-08-30T00:15:30Z \
        git -C "$TOPOLOGY_ROOT" merge --no-ff -qm 'merge approved execution PR' execution-pr
    fi
    TOPOLOGY_MERGE="$(git -C "$TOPOLOGY_ROOT" rev-parse HEAD)"
    expect_pass "$history/$strategy: merged record equals the PR blob" \
      assert_text "$TOPOLOGY_BLOB" "$(git -C "$TOPOLOGY_ROOT" rev-parse "HEAD:$EXECUTION_RECORD_PATH")"
    expect_pass "$history/$strategy: push first-parent base equals the pre-merge base" \
      assert_text "$EXECUTION_SPEC_REF" "$(git -C "$TOPOLOGY_ROOT" rev-parse HEAD^1)"
    expect_pass "$history/$strategy: Approved push head validates" \
      run_execution_validator "$TOPOLOGY_ROOT" "$(git -C "$TOPOLOGY_ROOT" rev-parse HEAD^1)"
    git -C "$TOPOLOGY_ROOT" update-ref refs/remotes/origin/develop "$TOPOLOGY_MERGE"
    expect_pass "$history/$strategy: clean merged gate prints the command without dispatch" \
      assert_output_only_merged_gate "$TOPOLOGY_ROOT" 1
    make_terminal_execution "$TOPOLOGY_RECORD" Cancelled "$TOPOLOGY_MERGE" "$EXECUTION_SPEC_REF"
    expect_pass "$history/$strategy: terminal transition binds the actual merge commit" \
      run_execution_validator "$TOPOLOGY_ROOT" "$TOPOLOGY_MERGE"
  done
done

CORPUS_ROOT="$TMP_DIR/execution-unselected-corpus"
git clone -q --shared "$EXECUTION_ROOT" "$CORPUS_ROOT"
configure_fixture_git_identity "$CORPUS_ROOT"
CORPUS_RECORD="$CORPUS_ROOT/docs/executions/release-safety/secondary-run.md"
make_command_reviewed_prepared "$CORPUS_RECORD" secondary-run "$EXECUTION_SPEC_REF"
set_execution_field "$CORPUS_RECORD" 'Command reviewed at' 2026-08-30T00:18:00Z
commit_execution_fixture "$CORPUS_ROOT" 'review unselected record' 2026-08-30T00:19:00Z
write_approved_execution "$CORPUS_RECORD" secondary-run "$EXECUTION_SPEC_REF"
set_execution_field "$CORPUS_RECORD" 'Command reviewed at' 2026-08-30T00:18:00Z
set_execution_field "$CORPUS_RECORD" 'Execution approved at' 2026-08-30T00:20:00Z
commit_execution_fixture "$CORPUS_ROOT" 'approve unselected record' 2026-08-30T00:21:00Z
git -C "$CORPUS_ROOT" update-ref refs/remotes/origin/develop HEAD
expect_pass 'target gate validates historical Pending in an unselected Approved record' \
  assert_output_only_merged_gate "$CORPUS_ROOT" 2
set_execution_field "$CORPUS_RECORD" Target 'secondary-target; Pending'
commit_execution_fixture "$CORPUS_ROOT" 'freeze malformed unselected fixture' 2026-08-30T00:22:00Z
git -C "$CORPUS_ROOT" update-ref refs/remotes/origin/develop HEAD
assert_unselected_record_blocks_gate() {
  local output status=0
  output="$(env PATH="$DISPATCH_BIN:$PATH" PINPOP_SYNTHETIC_DISPATCH_LOG="$DISPATCH_LOG" \
    PINPOP_ROOT_DIR="$CORPUS_ROOT" bash "$EXECUTION_VALIDATOR" \
    --require-merged-approved "$EXECUTION_RECORD_PATH" 2>&1)" || status=$?
  assert_text 1 "$status" || return 1
  grep -Fq 'secondary-run.md: Target must be concrete' <<<"$output" || return 1
  ! grep -Fq 'approved execution command:' <<<"$output" || return 1
  ! grep -Fq 'merged approval gate passed' <<<"$output" || return 1
  cmp -s "$CORPUS_ROOT/$EXECUTION_RECORD_PATH" "$TMP_DIR/approved-execution-record" \
    && [ -z "$(git -C "$CORPUS_ROOT" status --porcelain)" ] \
    && [ ! -e "$DISPATCH_LOG" ]
}
expect_pass 'malformed unselected record blocks a valid target with exit 1 and no command/dispatch' \
  assert_unselected_record_blocks_gate

printf '%s\n' dirty >"$EXECUTION_ROOT/gate-dirty.txt"
expect_fail "merged Approved gate rejects a dirty candidate" "completely clean worktree and index" \
  env PINPOP_ROOT_DIR="$EXECUTION_ROOT" bash "$EXECUTION_VALIDATOR" \
    --require-merged-approved "$EXECUTION_RECORD_PATH"
mv "$EXECUTION_ROOT/gate-dirty.txt" "$TMP_DIR/gate-dirty.txt"

commit_execution_fixture "$EXECUTION_ROOT" 'advance trusted base' 2026-08-30T00:15:30Z
EXECUTION_APPROVED_BASE="$(git -C "$EXECUTION_ROOT" rev-parse HEAD)"
expect_fail "merged Approved gate rejects HEAD and origin/develop mismatch" \
  "HEAD to exactly match origin/develop" \
  env PINPOP_ROOT_DIR="$EXECUTION_ROOT" bash "$EXECUTION_VALIDATOR" \
    --require-merged-approved "$EXECUTION_RECORD_PATH"

for terminal_status in Executed Failed Cancelled; do
  make_terminal_execution "$EXECUTION_RECORD" "$terminal_status" "$EXECUTION_APPROVAL_REF" "$EXECUTION_SPEC_REF"
  expect_pass "Approved transitions to $terminal_status" \
    run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"
done

make_terminal_execution "$EXECUTION_RECORD" Executed "$EXECUTION_APPROVAL_REF" "$EXECUTION_SPEC_REF"
set_execution_field "$EXECUTION_RECORD" 'Result reference' 'result-123; Pending'
expect_fail 'terminal result reference keeps strict Pending rejection' \
  'Result reference must be concrete' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"
make_terminal_execution "$EXECUTION_RECORD" Executed "$EXECUTION_APPROVAL_REF" "$EXECUTION_SPEC_REF"
set_execution_field "$EXECUTION_RECORD" 'Command review reference' 'changed-review; Pending'
expect_fail 'terminal transition retains the exact approved review reference' \
  'approved field changed after merge: Command review reference' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"
make_terminal_execution "$EXECUTION_RECORD" Executed "$EXECUTION_APPROVAL_REF" "$EXECUTION_SPEC_REF"
set_execution_field "$EXECUTION_RECORD" 'Execution approval reference' 'different-approval-123'
expect_fail 'terminal transition retains the exact approved approval reference' \
  'approved field changed after merge: Execution approval reference' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"
make_terminal_execution "$EXECUTION_RECORD" Executed "$EXECUTION_APPROVAL_REF" "$EXECUTION_SPEC_REF"
set_execution_section "$EXECUTION_RECORD" '## Verification Evidence' 'Fixture evidence is Pending.'
expect_fail 'terminal result evidence retains strict Pending rejection' \
  '## Verification Evidence contains TODO, TBD, or Pending placeholder text' \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"

# A later trusted first-parent snapshot with the same Approved bytes is valid.
make_terminal_execution "$EXECUTION_RECORD" Cancelled "$EXECUTION_APPROVED_BASE" "$EXECUTION_SPEC_REF"
expect_pass "terminal result accepts a valid noninitial Approved snapshot" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"

make_terminal_execution "$EXECUTION_RECORD" Failed "$EXECUTION_APPROVAL_REF" "$EXECUTION_SPEC_REF"
set_execution_field "$EXECUTION_RECORD" 'Exit code' 0
set_execution_section "$EXECUTION_RECORD" '## Verification Evidence' \
  'The last synthetic command exited 0, but final verification failed.'
expect_pass "Failed accepts exit 0 when overall verification fails" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"

set_execution_field "$EXECUTION_RECORD" 'Exit code' Unknown
set_execution_section "$EXECUTION_RECORD" '## Verification Evidence' \
  'A primary invocation was confirmed; simulated host loss left no recoverable final exit.'
set_execution_section "$EXECUTION_RECORD" '## External-State Impact' \
  'The isolated job ended; a partial fixture effect was confirmed, and its final result remains uncertain. No external state changed.'
set_execution_section "$EXECUTION_RECORD" '## Next Action' \
  'Stop retries and inspect the isolated partial effect before any separately approved follow-up.'
expect_pass "Failed accepts exact Unknown with existing evidence" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"
cp "$EXECUTION_RECORD" "$TMP_DIR/failed-unknown-record"
for bad_exit in N/A TODO unknown Unknown1 1Unknown; do
  set_execution_field "$EXECUTION_RECORD" 'Exit code' "$bad_exit"
  expect_fail "Failed rejects exit literal $bad_exit" "Failed requires Result: Fail" \
    run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"
done
cp "$TMP_DIR/failed-unknown-record" "$EXECUTION_RECORD"
for field in 'Execution actor' 'Started at' 'Finished at' 'Approval commit'; do
  set_execution_field "$EXECUTION_RECORD" "$field" TODO
  expect_fail "Failed Unknown retains required $field" "$field" \
    run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"
  cp "$TMP_DIR/failed-unknown-record" "$EXECUTION_RECORD"
done
set_execution_field "$EXECUTION_RECORD" Result Pass
expect_fail "Failed Unknown still requires overall Fail" "Failed requires Result: Fail" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"
for terminal_status in Executed Cancelled; do
  make_terminal_execution "$EXECUTION_RECORD" "$terminal_status" "$EXECUTION_APPROVAL_REF" "$EXECUTION_SPEC_REF"
  set_execution_field "$EXECUTION_RECORD" 'Exit code' Unknown
  expect_fail "$terminal_status rejects Unknown" "$terminal_status requires" \
    run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"
done

# Each terminal status (including Unknown) remains closed to gate/rewrite/delete.
for terminal_status in Executed Failed Cancelled; do
  terminal_root="$TMP_DIR/terminal-immutable-$terminal_status"
  git clone -q --shared "$EXECUTION_ROOT" "$terminal_root"
  configure_fixture_git_identity "$terminal_root"
  terminal_record="$terminal_root/$EXECUTION_RECORD_PATH"
  make_terminal_execution "$terminal_record" "$terminal_status" "$EXECUTION_APPROVAL_REF" "$EXECUTION_SPEC_REF"
  if [ "$terminal_status" = Failed ]; then
    cp "$TMP_DIR/failed-unknown-record" "$terminal_record"
  fi
  commit_execution_fixture "$terminal_root" "record $terminal_status" 2026-08-30T00:18:00Z
  terminal_ref="$(git -C "$terminal_root" rev-parse HEAD)"
  git -C "$terminal_root" update-ref refs/remotes/origin/develop "$terminal_ref"
  expect_fail "$terminal_status cannot pass merged Approved gate again" "must be Approved in both worktree" \
    env PINPOP_ROOT_DIR="$terminal_root" bash "$EXECUTION_VALIDATOR" \
      --require-merged-approved "$EXECUTION_RECORD_PATH"
  printf '%s\n' tamper >>"$terminal_record"
  expect_fail "$terminal_status rejects terminal mutation" "merged terminal execution record is immutable" \
    run_execution_validator "$terminal_root" "$terminal_ref"
  git -C "$terminal_root" show "$terminal_ref:$EXECUTION_RECORD_PATH" >"$terminal_record"
  mv "$terminal_record" "$TMP_DIR/deleted-$terminal_status-record"
  expect_fail "$terminal_status rejects terminal deletion" "cannot be deleted or renamed" \
    run_execution_validator "$terminal_root" "$terminal_ref"
done

make_terminal_execution "$EXECUTION_RECORD" Executed "$EXECUTION_APPROVAL_REF" "$EXECUTION_SPEC_REF"
set_execution_field "$EXECUTION_RECORD" 'Execution command' \
  'deploy-tool apply --target production --release release-safety'
expect_fail "terminal transition rejects Approved command drift" "approved field changed after merge" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"

make_terminal_execution "$EXECUTION_RECORD" Executed "$EXECUTION_APPROVAL_REF" "$EXECUTION_SPEC_REF"
set_execution_section "$EXECUTION_RECORD" '## Rollback Plan' '- Use a changed rollback procedure.'
expect_fail "terminal transition rejects Approved rollback drift" "approved section changed after merge" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_APPROVED_BASE"

make_terminal_execution "$EXECUTION_RECORD" Executed "$EXECUTION_APPROVAL_REF" "$EXECUTION_SPEC_REF"
commit_execution_fixture "$EXECUTION_ROOT" 'record execution result' 2026-08-30T00:18:00Z
EXECUTION_TERMINAL_REF="$(git -C "$EXECUTION_ROOT" rev-parse HEAD)"

set_execution_field "$EXECUTION_ROOT/docs/specs/features/release-safety/spec.md" \
  'Review result' 'Owner override'
commit_execution_fixture "$EXECUTION_ROOT" 'preserve historical owner override' 2026-08-30T00:19:00Z
EXECUTION_OVERRIDE_REF="$(git -C "$EXECUTION_ROOT" rev-parse HEAD)"
OWNER_RECORD="$EXECUTION_ROOT/docs/executions/release-safety/owner-override.md"
make_command_reviewed_prepared "$OWNER_RECORD" owner-override "$EXECUTION_OVERRIDE_REF"
expect_fail "Owner override high-risk spec cannot authorize a new execution" \
  "referenced spec must retain approved and passed review metadata" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_OVERRIDE_REF"
mv "$OWNER_RECORD" "$TMP_DIR/owner-override-record"

DIRECT_RECORD="$EXECUTION_ROOT/docs/executions/release-safety/direct-terminal.md"
make_terminal_execution "$DIRECT_RECORD" Executed "$EXECUTION_SPEC_REF" "$EXECUTION_OVERRIDE_REF" direct-terminal
expect_fail "terminal execution without an Approved base record fails" \
  "terminal execution record requires an Approved record" \
  run_execution_validator "$EXECUTION_ROOT" "$EXECUTION_OVERRIDE_REF"


# Execute only this local synthetic script, never the deploy-tool fixture text.
# Attempt logs live outside the checkout so Approved bytes and the gate stay clean.
verify_sequential_execution_result() (
  local final_status="$1" attempts="$2"
  local root="$TMP_DIR/retry-$final_status" record snapshot log command approved_ref base
  local attempt expected_exit actual_exit gate_output
  command='bash ./synthetic-execution.sh'
  log="$TMP_DIR/retry-$final_status.log"
  snapshot="$TMP_DIR/retry-$final_status.approved"
  git clone -q --shared "$EXECUTION_ROOT" "$root" || return 1
  configure_fixture_git_identity "$root" || return 1
  git -C "$root" checkout -qb "retry-$final_status" "$EXECUTION_SPEC_REF" || return 1
  record="$root/$EXECUTION_RECORD_PATH"
  cat >"$root/synthetic-execution.sh" <<'SH'
#!/usr/bin/env bash
set -euo pipefail
log="${PINPOP_SYNTHETIC_LOG:?}"
attempt=$(($(wc -l <"$log") + 1))
exit_code=7
if [ "$attempt" -ge 3 ]; then exit_code=0; fi
printf 'attempt %s exit %s\n' "$attempt" "$exit_code" >>"$log"
exit "$exit_code"
SH
  make_command_reviewed_prepared "$record" deploy-staging "$EXECUTION_SPEC_REF" || return 1
  set_execution_field "$record" 'Execution command' "$command" || return 1
  commit_execution_fixture "$root" 'review synthetic exact command' 2026-08-30T00:13:00Z || return 1
  write_approved_execution "$record" deploy-staging "$EXECUTION_SPEC_REF" || return 1
  set_execution_field "$record" 'Execution command' "$command" || return 1
  run_execution_validator "$root" HEAD || return 1
  commit_execution_fixture "$root" 'approve synthetic retries' 2026-08-30T00:15:00Z || return 1
  approved_ref="$(git -C "$root" rev-parse HEAD)"
  cp "$record" "$snapshot" || return 1
  # Use a valid later Approved snapshot, not necessarily the approval introduction.
  printf '%s\n' unrelated >"$root/unrelated.txt"
  commit_execution_fixture "$root" 'advance unrelated trusted content' 2026-08-30T00:15:30Z || return 1
  base="$(git -C "$root" rev-parse HEAD)"
  git -C "$root" update-ref refs/remotes/origin/develop "$base" || return 1
  : >"$log"
  cd "$root" || return 1
  if [ "$final_status" = Cancelled ]; then
    printf '%s\n' dirty >gate-dirty.txt
    if gate_output="$(PINPOP_ROOT_DIR="$root" bash "$EXECUTION_VALIDATOR" \
      --require-merged-approved "$EXECUTION_RECORD_PATH" 2>&1)"; then
      return 1
    fi
    [[ "$gate_output" == *'completely clean worktree and index'* ]] || return 1
    mv gate-dirty.txt "$TMP_DIR/retry-cancelled-dirty" || return 1
  fi
  for ((attempt = 1; attempt <= attempts; attempt++)); do
    cmp -s "$record" "$snapshot" || return 1
    gate_output="$(PINPOP_ROOT_DIR="$root" bash "$EXECUTION_VALIDATOR" \
      --require-merged-approved "$EXECUTION_RECORD_PATH")" || return 1
    [[ "$gate_output" == *"$command"* ]] || return 1
    actual_exit=0
    PINPOP_SYNTHETIC_LOG="$log" bash ./synthetic-execution.sh || actual_exit=$?
    expected_exit=7
    if [ "$attempt" -eq 3 ]; then expected_exit=0; fi
    assert_text "$expected_exit" "$actual_exit" || return 1
    cmp -s "$record" "$snapshot" || return 1
    assert_text '' "$(git status --porcelain)" || return 1
  done
  assert_count "$attempts" '^attempt [0-9]+ exit [0-9]+$' "$log" || return 1
  # One final transition retains all preceding failure evidence.
  make_terminal_execution "$record" "$final_status" "$base" "$EXECUTION_SPEC_REF" || return 1
  set_execution_field "$record" 'Execution command' "$command" || return 1
  if [ "$final_status" = Cancelled ]; then
    set_execution_section "$record" '## Verification Evidence' \
      "Zero primary invocations; dirty-candidate gate failed at $base. The existing Approved snapshot was recovered from Git history; no successful gate is claimed." || return 1
  else
    set_execution_field "$record" 'Exit code' "$actual_exit" || return 1
    set_execution_section "$record" '## Verification Evidence' \
      "$attempts sequential primary invocations by release-operator, within the synthetic 00:16 to 00:17 window. Gate refs: $base; Approved bytes unchanged from $approved_ref. No environment repair was needed.
$(cat "$log")" || return 1
  fi
  run_execution_validator "$root" "$base" || return 1
  commit_execution_fixture "$root" "record final $final_status" 2026-08-30T00:18:00Z || return 1
  assert_text 1 "$(git rev-list --count "$base..HEAD")" || return 1
)

expect_pass "same Approved exact command fails twice then succeeds in one terminal result" \
  verify_sequential_execution_result Executed 3
expect_pass "same Approved exact command fails twice then closes with its last actual exit" \
  verify_sequential_execution_result Failed 2
expect_pass "zero-invocation Cancelled uses real approval evidence without a successful gate" \
  verify_sequential_execution_result Cancelled 0

OPAQUE_ROOT="$TMP_DIR/execution-opaque"
init_repo "$OPAQUE_ROOT"
git -C "$OPAQUE_ROOT" config core.fileMode true
mkdir -p "$OPAQUE_ROOT/docs/executions/legacy"
cp "$ROOT_DIR/docs/executions/README.md" "$ROOT_DIR/docs/executions/execution.template.md" \
  "$OPAQUE_ROOT/docs/executions/"
OPAQUE_PATH="docs/executions/legacy/opaque.md"
OPAQUE_RECORD="$OPAQUE_ROOT/$OPAQUE_PATH"
printf '%s\n' '# Historical opaque execution' 'Status: Failed' 'schema: intentionally-pre-v2' >"$OPAQUE_RECORD"
commit_execution_fixture "$OPAQUE_ROOT" 'record historical opaque terminal' 2026-08-30T00:00:00Z
OPAQUE_BASE="$(git -C "$OPAQUE_ROOT" rev-parse HEAD)"
cp "$OPAQUE_RECORD" "$TMP_DIR/opaque-terminal-snapshot"
expect_pass "unchanged historical terminal bytes skip current schema parsing" \
  run_execution_validator "$OPAQUE_ROOT" "$OPAQUE_BASE"

printf '%s\n' tamper >>"$OPAQUE_RECORD"
expect_fail "opaque terminal rejects unstaged content mutation" "merged terminal execution record is immutable" \
  run_execution_validator "$OPAQUE_ROOT" "$OPAQUE_BASE"
cp "$TMP_DIR/opaque-terminal-snapshot" "$OPAQUE_RECORD"

printf '%s\n' staged-tamper >>"$OPAQUE_RECORD"
git -C "$OPAQUE_ROOT" add "$OPAQUE_PATH"
cp "$TMP_DIR/opaque-terminal-snapshot" "$OPAQUE_RECORD"
expect_fail "opaque terminal rejects staged bytes hidden by base-looking worktree" \
  "merged terminal execution record is immutable" run_execution_validator "$OPAQUE_ROOT" "$OPAQUE_BASE"
git -C "$OPAQUE_ROOT" add "$OPAQUE_PATH"

chmod +x "$OPAQUE_RECORD"
expect_fail "opaque terminal rejects executable worktree mode" "merged terminal execution record is immutable" \
  run_execution_validator "$OPAQUE_ROOT" "$OPAQUE_BASE"
chmod -x "$OPAQUE_RECORD"

mv "$OPAQUE_RECORD" "$TMP_DIR/deleted-opaque-record"
expect_fail "opaque terminal rejects deletion or rename" "cannot be deleted or renamed" \
  run_execution_validator "$OPAQUE_ROOT" "$OPAQUE_BASE"
mv "$TMP_DIR/deleted-opaque-record" "$OPAQUE_RECORD"

printf '%s\n' committed-tamper >>"$OPAQUE_RECORD"
commit_execution_fixture "$OPAQUE_ROOT" 'tamper opaque terminal in HEAD' 2026-08-30T00:01:00Z
cp "$TMP_DIR/opaque-terminal-snapshot" "$OPAQUE_RECORD"
expect_fail "opaque terminal rejects committed HEAD and index mutation" \
  "merged terminal execution record is immutable" run_execution_validator "$OPAQUE_ROOT" "$OPAQUE_BASE"

exercise_paid_pilot_worker_deadlines() {
  local fixture="$TMP_DIR/worker-deadlines"
  init_repo "$fixture"
  cat >"$fixture/adapter.mjs" <<'ADAPTER'
import assert from 'node:assert/strict';

export function checkInput(input, config) {
  assert.equal(arguments.length, 2);
  return input.marker === 'synthetic' && config.version === 1;
}

function observeDeadline({ deadlineNs, signal }) {
  assert(signal instanceof AbortSignal && !signal.aborted);
  assert(deadlineNs - process.hrtime.bigint() > 0n);
  return deadlineNs;
}

export const verifyTargets = observeDeadline;
export const verifyAccount = observeDeadline;
export const dispatch = observeDeadline;
export const cleanup = observeDeadline;
export const readResult = observeDeadline;
export const readQuota = observeDeadline;
export const observeResources = observeDeadline;
export const prepareArm = observeDeadline;

let preparedDeadlineNs;
export function prepareOfferJob(args) {
  preparedDeadlineNs = observeDeadline(args);
}
export async function offerJob(args) {
  const deadlineNs = observeDeadline(args);
  return { deadlineNs, preparedDeadlineNs, granted: await args.beforeSend() };
}
ADAPTER
  commit_execution_fixture "$fixture" 'freeze synthetic deadline adapter' 2026-11-16T00:00:00Z
  cat >"$TMP_DIR/worker-deadlines.mjs" <<'DRIVER'
import assert from 'node:assert/strict';
import { on } from 'node:events';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { Worker } from 'node:worker_threads';

const [root, fixture, candidate] = process.argv.slice(2);
const { adapterProxy } = await import(pathToFileURL(join(root, 'scripts/harness/paid-work-pilot.mjs')));
const adapter = 'adapter.mjs';
const expiry = seconds => new Date(Date.now() + seconds * 1000).toISOString();
const after = seconds => process.hrtime.bigint() + BigInt(seconds) * 1_000_000_000n;
const input = { marker: 'synthetic', rightsExpiresAt: expiry(120) };
const signal = AbortSignal.timeout(30_000);
const configFor = version => ({ version, runtime: { adapter } });
const v1 = adapterProxy(fixture, { config: configFor(1), candidate });
assert.equal(await v1.checkInput(input, configFor(1), signal, after(10)), true);
for (const method of ['verifyTargets', 'verifyAccount', 'dispatch', 'cleanup']) {
  const deadlineNs = after(10);
  assert.equal(await v1[method]({ input, signal, deadlineNs }), deadlineNs, method);
}
await assert.rejects(v1.dispatch({ input, signal, deadlineNs: after(-1) }), /adapter failed/);
await assert.rejects(v1.dispatch({
  input: { ...input, rightsExpiresAt: expiry(-1) }, signal, deadlineNs: after(10),
}), /adapter failed/);

for (const version of [2, 3]) {
  const proxy = adapterProxy(fixture, { config: configFor(version), candidate });
  const deadlineNs = after(10);
  const methods = ['readResult', 'readQuota', 'observeResources'];
  if (version === 3) methods.push('prepareArm');
  for (const method of methods) {
    assert.equal(await proxy[method]({ signal, deadlineNs }), deadlineNs, method);
  }
  const result = await proxy.offerJob({
    input, signal, deadlineNs, latestStartNs: after(5), onAdmission: () => false,
  });
  assert.equal(result.deadlineNs, deadlineNs);
  assert.equal(result.granted, false);
  assert.equal(result.sent, false);
}

const preparedDeadlineNs = after(20);
const executionDeadlineNs = preparedDeadlineNs - 5_000_000_000n;
const worker = new Worker(pathToFileURL(join(root, 'scripts/harness/paid-pilot-adapter-worker.mjs')), {
  env: {}, execArgv: [],
  workerData: {
    root: fixture, candidate, adapter, version: 3, method: 'offerJob', prepared: true,
    // A value in callback args must not override either trusted Worker deadline.
    args: [{ jobSeq: 0, input, deadlineNs: 0n }],
    deadlineNs: preparedDeadlineNs, campaignDeadlineNs: after(25),
  },
});
let verified = false;
try {
  for await (const [message] of on(worker, 'message', { signal, close: ['exit'] })) {
    if (message.event === 'offer-ready') {
      assert.equal(message.jobSeq, 0);
      worker.postMessage({
        event: 'offer-start', jobSeq: 0, deadlineNs: executionDeadlineNs,
        latestStartNs: executionDeadlineNs - 1_000_000_000n,
      });
    } else if (message.event === 'admission-request') {
      worker.postMessage({ event: 'admission-grant', allowed: true });
    } else {
      assert.equal(message.ok, true);
      assert.equal(message.value.preparedDeadlineNs, preparedDeadlineNs);
      assert.equal(message.value.deadlineNs, executionDeadlineNs);
      assert.equal(message.value.granted, true);
      assert.equal(message.value.sent, true);
      verified = true;
      break;
    }
  }
  assert.equal(verified, true, 'prepared Worker must finish with an offer result');
} finally {
  await worker.terminate();
}
DRIVER
  node "$TMP_DIR/worker-deadlines.mjs" "$ROOT_DIR" "$fixture" "$(git -C "$fixture" rev-parse HEAD)"
}

expect_pass "paid pilot Worker forwards trusted deadlines to actual adapter callbacks" \
  exercise_paid_pilot_worker_deadlines

expect_pass "paid pilot candidate, approval, ledger and supervisor hostile fixtures" \
  node --test "$ROOT_DIR/scripts/harness/tests/paid-pilot.mjs"
expect_pass "paid pilot disposable PostgreSQL claim and CAS integration" \
  node "$ROOT_DIR/scripts/harness/tests/paid-pilot-postgres.mjs"
