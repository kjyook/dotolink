#!/usr/bin/env bash

# The actual bridge is exercised with a byte-identical helper beside it, including
# command substitutions/pipelines; shell variables alone cannot cache those reads.
node --input-type=module - "$ROOT_DIR" "$TMP_DIR" <<'JS'
import assert from 'node:assert/strict';
import {readFileSync, writeFileSync, mkdirSync, copyFileSync} from 'node:fs';
import {join} from 'node:path';
import {spawnSync} from 'node:child_process';
const [root, temp] = process.argv.slice(2);
const directory = join(temp, 'projection-probe'); mkdirSync(directory);
copyFileSync(join(root, 'scripts/harness/document-projections.mjs'), join(directory, 'document-projections.mjs'));
const functions = ['field_value', 'section_content', 'markdown_heading_lines', 'is_iso_timestamp', 'timestamps_in_order'];
const document = '# Spec: Probe\nStatus: Ready\nStatus: Ignored\nCreated at: 2026-02-28T10:00:00+09:00\nApproved at: 2026-02-28T01:00:00Z\nInvalid at: 2026-02-30T00:00:00Z\n\n## Intent\nbody\n```md\n## Not a heading\n```\n## Scope\nend\n';
const file=join(directory,'input.md'), calls=join(directory,'calls');
for (const validator of ['validate-specs.sh','validate-executions.sh']) {
  const source=readFileSync(join(root,'scripts/harness',validator),'utf8');
  const bridge=source.slice(source.indexOf('# Private, per-invocation projections.'), source.indexOf('# End private document projections.')+'# End private document projections.'.length);
  function extract(name) {
    const start=source.indexOf(`${name}() {\n`); let end=source.indexOf('\n}',start)+2;
    if (source.slice(start,end).includes("<<'JS'")) end=source.indexOf('\nJS\n}',start)+5;
    return source.slice(start,end);
  }
  const program=join(directory,validator);
  const wrappers=functions.map(extract).join('\n');
  const prefix=`set -euo pipefail\n${source.match(/^DOCUMENT_HELPER=.*$/m)[0]}\nTMP_DIR="$(mktemp -d)"\n${bridge}\n${wrappers}\nnode() { printf 'node\\n' >>"$CALLS"; command "$REAL_NODE" "$@"; }\n`;
  const run=body=>spawnSync('bash',[program],{env:{...process.env, REAL_NODE:process.execPath, CALLS:calls, INPUT:file}, encoding:'utf8'});
  writeFileSync(file,document); writeFileSync(calls,'');
  writeFileSync(program,prefix+String.raw`
[ "$(field_value "$INPUT" Status)" = Ready ]
for iteration in 1 2 3; do
  section_content "$INPUT" '## Intent' | grep -q '## Not a heading'
  [ "$(markdown_heading_lines "$INPUT" | wc -l | tr -d ' ')" = 3 ]
  is_iso_timestamp "$(field_value "$INPUT" 'Created at')"
  ! is_iso_timestamp "$(field_value "$INPUT" 'Invalid at')"
  timestamps_in_order "$(field_value "$INPUT" 'Created at')" "$(field_value "$INPUT" 'Approved at')"
done
[ "$(wc -l <"$CALLS" | tr -d ' ')" = 1 ]
cp -p "$INPUT" "$INPUT.saved"
sed 's/Status: Ready/Status: Other/' "$INPUT.saved" >"$INPUT"
touch -r "$INPUT.saved" "$INPUT"
[ "$(field_value "$INPUT" Status)" = Other ]
[ "$(wc -l <"$CALLS" | tr -d ' ')" = 2 ]
cp -p "$INPUT.saved" "$INPUT"
[ "$(field_value "$INPUT" Status)" = Ready ]
[ "$(wc -l <"$CALLS" | tr -d ' ')" = 2 ]
`);
  let result=run(); assert.equal(result.status,0,result.stdout+result.stderr);
  // New validator invocation must generate again, not reuse the previous process.
  writeFileSync(program,prefix+'field_value "$INPUT" Status >/dev/null\n');
  result=run();assert.equal(result.status,0,result.stderr);
  assert.equal(readFileSync(calls,'utf8').trim().split('\n').length,3);
  // Metadata keeps native awk byte behavior, including platform-specific NUL handling.
  for (const value of [Buffer.from('Ready\0Pending'), Buffer.from([0xff, 0x41]), Buffer.from('Ready\r')]) {
    writeFileSync(file,Buffer.concat([Buffer.from('Status: '),value,Buffer.from('\n## Intent\nbody\n')]));
    writeFileSync(program,prefix+String.raw`
field_value "$INPUT" Status >"$INPUT.projected"
awk -v prefix='Status: ' '/^## / {exit} index($0,prefix)==1 {print substr($0,length(prefix)+1); exit}' "$INPUT" >"$INPUT.original"
cmp "$INPUT.projected" "$INPUT.original"
`);
    const baseline=spawnSync('awk',['-v','prefix=Status: ','/^## / {exit} index($0,prefix)==1 {print substr($0,length(prefix)+1); exit}',file]);
    result=run();
    if (baseline.status === 0) assert.equal(result.status,0,result.stderr);
    else { assert.notEqual(result.status,0); assert.match(result.stderr,/document projection failed/); }
  }
  // A tool failure must reach the process exit even when a caller ignores it.
  for (const fault of ['return 1', 'printf partial; return 1', 'printf wrong', 'printf "document-projection-v1\\n\\n"']) {
    writeFileSync(program,prefix+`node() { ${fault}; }\nfield_value "$INPUT" Status >/dev/null || true\n`);
    result=run(); assert.notEqual(result.status,0); assert.match(result.stderr,/document projection failed/);
  }
}
console.log('projection snapshots: 1 generation for repeated lookups, 2 for changed bytes, 3 after new invocation; tool failures rejected');
JS
passed=$((passed + 1))

ARTIFACT_SPEC="docs/specs/features/artifact-demo/spec.md"
ARTIFACT_WORK="docs/specs/features/artifact-demo/work-items/demo-work.md"
ARTIFACT_PATHS="$TMP_DIR/artifact-validation-paths.nul"

prepare_artifact_root() {
  node "$ROOT_DIR/scripts/harness/tests/artifact-fixture.mjs" "$ROOT_DIR" "$1" "${2:-planned}"
}

prepare_artifact_fixture() {
  ARTIFACT_ROOT="$TMP_DIR/artifact-validation"
  prepare_artifact_root "$ARTIFACT_ROOT"
  ARTIFACT_BASE_REF="$(git -C "$ARTIFACT_ROOT" rev-parse HEAD)"
}

replace_artifact_text() {
  local path="$1" before="$2" after="$3"
  node - "$path" "$before" "$after" <<'JS'
const fs = require('fs');
const [path, before, after] = process.argv.slice(2);
const source = fs.readFileSync(path, 'utf8');
if (!source.includes(before) || source.indexOf(before) !== source.lastIndexOf(before)) process.exit(1);
fs.writeFileSync(path, source.replace(before, after));
JS
}

run_focused_specs() {
  # Relative invocation must resolve the helper before the validator enters the
  # synthetic root, which deliberately need not contain the executing helper.
  ( cd "$ROOT_DIR" &&
    PINPOP_ROOT_DIR="$ARTIFACT_ROOT" \
    PINPOP_BASE_REF="${ARTIFACT_BASE_REF:-HEAD}" \
    PINPOP_SKIP_BASE_REVIEWED=1 \
    PINPOP_CHANGED_PATHS_DATASET="$ARTIFACT_PATHS" \
      bash scripts/harness/validate-specs.sh )
}

run_focused_work_items() {
  PINPOP_ROOT_DIR="$ARTIFACT_ROOT" \
  PINPOP_BASE_REF="${ARTIFACT_BASE_REF:-HEAD}" \
  PINPOP_SKIP_BASE_REVIEWED=1 \
  PINPOP_CHANGED_PATHS_DATASET="$ARTIFACT_PATHS" \
    node "$ROOT_DIR/scripts/harness/validate-work-items.mjs"
}

run_all_specs() {
  PINPOP_ROOT_DIR="$ARTIFACT_ROOT" \
  PINPOP_BASE_REF="$ARTIFACT_BASE_REF" \
  PINPOP_SKIP_BASE_REVIEWED=1 \
  PINPOP_CHANGED_PATHS_DATASET= \
    bash "$ROOT_DIR/scripts/harness/validate-specs.sh"
}

run_all_work_items() {
  PINPOP_ROOT_DIR="$ARTIFACT_ROOT" \
  PINPOP_BASE_REF="$ARTIFACT_BASE_REF" \
  PINPOP_SKIP_BASE_REVIEWED=1 \
  PINPOP_CHANGED_PATHS_DATASET= \
    node "$ROOT_DIR/scripts/harness/validate-work-items.mjs"
}


prepare_artifact_fixture
write_nul "$ARTIFACT_PATHS" "$ARTIFACT_SPEC"
expect_pass "focused spec validation accepts the selected active Approved artifact" run_focused_specs

cp "$ARTIFACT_ROOT/$ARTIFACT_SPEC" "$TMP_DIR/artifact-spec-snapshot"
replace_artifact_text "$ARTIFACT_ROOT/$ARTIFACT_SPEC" 'Status: Approved' 'Status: Bogus'
expect_fail "focused spec validation rejects malformed current artifact content" "invalid Status" run_focused_specs
cp "$TMP_DIR/artifact-spec-snapshot" "$ARTIFACT_ROOT/$ARTIFACT_SPEC"

write_nul "$ARTIFACT_PATHS" "$ARTIFACT_WORK"
expect_pass "focused work validation accepts the selected Planned work item" run_focused_work_items

ARTIFACT_PATH_SCOPE="$(grep -m1 '^Path scope: ' "$ARTIFACT_ROOT/$ARTIFACT_WORK")"
replace_artifact_text "$ARTIFACT_ROOT/$ARTIFACT_WORK" \
  "$ARTIFACT_PATH_SCOPE" 'Path scope: ../'
expect_fail "focused work validation rejects malformed current Path scope" "invalid canonical Path scope" run_focused_work_items

# Real schema pairwise matrix: every status, domain, optional-section shape and
# representation value appears, and every pair of axis values is covered.
DOMAIN_ROOT_FIXTURE="$TMP_DIR/artifact-domain-review"
node --input-type=module - "$ROOT_DIR" "$DOMAIN_ROOT_FIXTURE" <<'JS'
import { createArtifactFixture } from './scripts/harness/tests/artifact-fixture.mjs';
const [source, root] = process.argv.slice(2);
const fixture = createArtifactFixture(source, root);
for (const domain of ['none', 'auth-identity']) {
  for (const shape of ['absent', 'notes']) {
    fixture.addFeature(`domain-${domain}-${shape}`, {
      affectedDomain: domain === 'none' ? null : domain,
      domainReview: shape === 'absent' ? null : 'Assignments:\n- auth-identity: unassigned-actor\n\nResult: Fail',
    });
  }
}
JS
ARTIFACT_ROOT="$DOMAIN_ROOT_FIXTURE"
ARTIFACT_BASE_REF="$(git -C "$ARTIFACT_ROOT" rev-parse HEAD)"
ARTIFACT_PATHS="$TMP_DIR/domain-review-paths.nul"
for domain in none auth-identity; do
  for shape in absent notes; do
    cp "$ARTIFACT_ROOT/docs/specs/features/domain-$domain-$shape/spec.md" \
      "$TMP_DIR/domain-$domain-$shape-approved"
  done
done
run_domain_review_case() {
  local representation="$1" status="$2" domain="$3" shape="$4"
  DOMAIN_SPEC="docs/specs/features/domain-$domain-$shape/spec.md"
  node - "$TMP_DIR/domain-$domain-$shape-approved" "$ARTIFACT_ROOT/$DOMAIN_SPEC" "$status" <<'JS'
const fs = require('fs');
const [snapshot, file, status] = process.argv.slice(2);
let source = fs.readFileSync(snapshot, 'utf8').replace('Status: Approved', `Status: ${status}`);
if (status !== 'Approved') source = source.replace('Approval: Approved', 'Approval: Pending')
  .replace(/^Approved by: .*$/m, 'Approved by: TODO').replace(/^Approved at: .*$/m, 'Approved at: TODO')
  .replace(/^Approval reference: .*$/m, 'Approval reference: TODO');
fs.writeFileSync(file, source);
JS
  write_nul "$ARTIFACT_PATHS" "$DOMAIN_SPEC"
  expect_pass "$representation $status $domain accepts $shape Domain Review without a reviewer gate" run_focused_specs
  cp "$TMP_DIR/domain-$domain-$shape-approved" "$ARTIFACT_ROOT/$DOMAIN_SPEC"
}
run_domain_review_case new Draft none absent
run_domain_review_case new Ready auth-identity absent
run_domain_review_case new Approved auth-identity notes
git -C "$ARTIFACT_ROOT" add docs/specs/features
git -C "$ARTIFACT_ROOT" commit -qm 'freeze both domain spec shapes in the base'
ARTIFACT_BASE_REF="$(git -C "$ARTIFACT_ROOT" rev-parse HEAD)"
run_domain_review_case existing Draft auth-identity notes
run_domain_review_case existing Ready none notes
run_domain_review_case existing Approved none absent

DOMAIN_SPEC="docs/specs/features/domain-auth-identity-notes/spec.md"
DOMAIN_FILE="$ARTIFACT_ROOT/$DOMAIN_SPEC"
DOMAIN_SNAPSHOT="$TMP_DIR/domain-auth-identity-notes-approved"
write_nul "$ARTIFACT_PATHS" "$DOMAIN_SPEC"
for notes in '' 'Result: Pending' 'Result: Pass'; do
  cp "$DOMAIN_SNAPSHOT" "$DOMAIN_FILE"
  replace_artifact_text "$DOMAIN_FILE" $'Assignments:\n- auth-identity: unassigned-actor\n\nResult: Fail' "$notes"
  expect_pass "optional Domain Review body [$notes] is not an approval authority" run_focused_specs
done
replace_artifact_text "$DOMAIN_FILE" 'Approval: Approved' 'Approval: Pending'
expect_fail "Domain Review Pass cannot replace user approval" 'Approval must be Approved' run_focused_specs

# Every mutation starts from a valid Approved snapshot; assert replacement hits.
domain_mutation_rejected() {
  local label="$1" diagnostic="$2" before="$3" after="$4"
  cp "$DOMAIN_SNAPSHOT" "$DOMAIN_FILE"
  replace_artifact_text "$DOMAIN_FILE" "$before" "$after"
  expect_fail "$label" "$diagnostic" run_focused_specs
}
domain_mutation_rejected 'duplicate optional heading is rejected' 'rendered headings must match' \
  '## Domain Review' $'## Domain Review\n\n## Domain Review'
cp "$DOMAIN_SNAPSHOT" "$DOMAIN_FILE"
replace_artifact_text "$DOMAIN_FILE" '## Domain Review' '## Temporary Swap'
replace_artifact_text "$DOMAIN_FILE" '## Domain Impact' '## Domain Review'
replace_artifact_text "$DOMAIN_FILE" '## Temporary Swap' '## Domain Impact'
expect_fail 'single optional heading in the wrong position is rejected' 'rendered headings must match' run_focused_specs
domain_mutation_rejected 'indented optional heading is rejected' 'rendered headings must match' \
  '## Domain Review' ' ## Domain Review'
domain_mutation_rejected 'hidden optional heading is rejected' 'domain contract must not contain raw HTML' \
  '## Domain Review' $'<!--\n## Domain Review\n-->'
# Draft still defers semantic fields, but keeps the common raw-HTML structure guard.
cp "$DOMAIN_SNAPSHOT" "$DOMAIN_FILE"
replace_artifact_text "$DOMAIN_FILE" 'Status: Approved' 'Status: Draft'
replace_artifact_text "$DOMAIN_FILE" 'Approval: Approved' 'Approval: Pending'
replace_artifact_text "$DOMAIN_FILE" 'Approved by: fixture-approver' 'Approved by: TODO'
replace_artifact_text "$DOMAIN_FILE" 'Approved at: 2026-09-01T00:00:00Z' 'Approved at: TODO'
replace_artifact_text "$DOMAIN_FILE" 'Approval reference: synthetic approval' 'Approval reference: TODO'
replace_artifact_text "$DOMAIN_FILE" '## Domain Review' $'<!--\n## Domain Review\n-->'
expect_fail 'Draft rejects a comment-hidden optional heading' 'domain contract must not contain raw HTML' run_focused_specs
replace_artifact_text "$DOMAIN_FILE" $'<!--\n## Domain Review\n-->' $'`<!--` is a literal example.\n\n## Domain Review'
expect_pass 'Draft inline code does not start a hidden optional section' run_focused_specs
replace_artifact_text "$DOMAIN_FILE" '`<!--` is a literal example.' $'```md\n<!--\n```'
expect_pass 'Draft fenced comment opener does not hide the real optional section' run_focused_specs
replace_artifact_text "$DOMAIN_FILE" $'```md\n<!--\n```' $'```md <!--\nexample\n```'
expect_pass 'Draft fence info comment token does not hide the real optional section' run_focused_specs
replace_artifact_text "$DOMAIN_FILE" $'```md <!--\nexample\n```' $'<!--\n```\n-->'
expect_fail 'Draft rejects a fence hidden inside a raw HTML comment' 'domain contract must not contain raw HTML' run_focused_specs
replace_artifact_text "$DOMAIN_FILE" $'<!--\n```\n-->' ''
cp "$DOMAIN_FILE" "$TMP_DIR/domain-review-draft"
replace_artifact_text "$DOMAIN_FILE" '## Domain Review' $'<details>\n## Domain Review\n</details>'
expect_fail 'Draft rejects an optional heading inside representative raw HTML' 'domain contract must not contain raw HTML' run_focused_specs
domain_mutation_rejected 'unknown H2 remains rejected' 'rendered headings must match' \
  '## Domain Review' '## Domain Notes'
cp "$DOMAIN_SNAPSHOT" "$DOMAIN_FILE"
replace_artifact_text "$DOMAIN_FILE" '## Domain Review' $'```md\n## Domain Review\n```\n\n## Domain Review'
expect_pass 'fenced optional heading does not count as another section' run_focused_specs
replace_artifact_text "$DOMAIN_FILE" $'## Implementation Plan\n' $'## Domain Review\n\n## Implementation Plan\n'
expect_fail 'fenced example cannot mask actual duplicate sections' 'rendered headings must match' run_focused_specs

domain_mutation_rejected 'unknown domain remains rejected' 'invalid affected domain' \
  'Affected domains: auth-identity' 'Affected domains: unknown-domain'
domain_mutation_rejected 'duplicate domain remains rejected' 'duplicate domain slugs' \
  'Affected domains: auth-identity' 'Affected domains: auth-identity, auth-identity'
domain_mutation_rejected 'none mixed with a domain remains rejected' 'none cannot be combined' \
  'Affected domains: auth-identity' 'Affected domains: none, auth-identity'
for reference in README auth-identity; do
  domain_mutation_rejected "missing $reference domain reference remains rejected" 'Domain references must exactly include' \
    "- \`docs/rules/domains/$reference.md\`" ''
done
domain_mutation_rejected 'extra domain reference remains rejected' 'Domain references must exactly include' \
  'Domain references:' $'Domain references:\n- `docs/rules/domains/input-sources.md`'
domain_mutation_rejected 'unaffected handoff endpoint remains rejected' 'endpoints must both be listed' \
  '- None: Synthetic repository controls only.' '- auth-identity -> input-sources: Synthetic handoff.'
domain_mutation_rejected 'missing handoff reason remains rejected' 'None requires a concrete reason' \
  '- None: Synthetic repository controls only.' '- None: '
domain_mutation_rejected 'missing deviation authority remains rejected' 'must reference an accepted ADR' \
  $'Deviations:\n- None' $'Deviations:\n- auth-identity: Synthetic decision | Reason: Synthetic reason | Authority: docs/decisions/absent.md'
domain_mutation_rejected 'CBT forbidden meaning remains rejected across Domain Impact' 'CBT impact must not redefine' \
  '- None: Synthetic repository controls only.' '- None: Synthetic confidence threshold.'
domain_mutation_rejected 'CBT missing provenance remains rejected' 'CBT impact must mention provenance' \
  'CBT impact: Not applicable: No product behavior.' 'CBT impact: Caption Body Visible Text coverage.'
cp "$TMP_DIR/domain-none-notes-approved" "$DOMAIN_FILE"
# Keep its slug/path identity so the failure is specifically the missing reason.
replace_artifact_text "$DOMAIN_FILE" 'Feature slug: `domain-none-notes`' 'Feature slug: `domain-auth-identity-notes`'
replace_artifact_text "$DOMAIN_FILE" 'No affected domain reason: Synthetic repository controls only.' 'No affected domain reason: '
expect_fail 'none still requires a concrete non-impact reason' 'none requires a concrete No affected domain reason' run_focused_specs
cp "$DOMAIN_SNAPSHOT" "$DOMAIN_FILE"
DOMAIN_CATALOG="$ARTIFACT_ROOT/docs/rules/domains/README.md"
cp "$DOMAIN_CATALOG" "$TMP_DIR/domain-catalog-snapshot"
expect_pass 'catalog without reviewer ownership remains valid' run_focused_specs
replace_artifact_text "$DOMAIN_CATALOG" '[Auth & Identity](auth-identity.md)' '[Auth & Identity](missing.md)'
expect_fail 'catalog still requires exact domain file coverage' 'catalog links must exactly cover' run_focused_specs
cp "$TMP_DIR/domain-catalog-snapshot" "$DOMAIN_CATALOG"
replace_artifact_text "$DOMAIN_CATALOG" 'Status: Proposed' 'Status: Accepted'
expect_fail 'catalog still requires Proposed status' 'README.md must declare Status: Proposed' run_focused_specs
cp "$TMP_DIR/domain-catalog-snapshot" "$DOMAIN_CATALOG"

# A malformed optional heading in staged/committed content cannot be hidden by
# restoring valid worktree bytes. Both sources must still be checked.
replace_artifact_text "$DOMAIN_FILE" '## Domain Review' $'## Domain Review\n\n## Domain Review'
git -C "$ARTIFACT_ROOT" add "$DOMAIN_SPEC"
cp "$DOMAIN_SNAPSHOT" "$DOMAIN_FILE"
expect_fail 'staged duplicate optional heading cannot hide behind valid current content' \
  'staged spec content' run_focused_specs
git -C "$ARTIFACT_ROOT" commit -qm 'commit malformed optional heading'
git -C "$ARTIFACT_ROOT" add "$DOMAIN_SPEC"
expect_fail 'committed duplicate optional heading cannot hide behind valid staged content' \
  'committed or staged spec content' run_focused_specs

ARTIFACT_DELETE_ROOT="$TMP_DIR/artifact-staged-delete-shadow"
prepare_artifact_root "$ARTIFACT_DELETE_ROOT"
ARTIFACT_DELETE_BASE="$(git -C "$ARTIFACT_DELETE_ROOT" rev-parse HEAD)"
ARTIFACT_DELETE_SPEC="docs/specs/features/shadow-new-spec/spec.md"
ARTIFACT_DELETE_REVIEW="docs/specs/features/shadow-new-spec/review.md"
ARTIFACT_DELETE_NONCANONICAL="docs/specs/features/shadow-new-spec/evil.txt"
ARTIFACT_DELETE_WORK="docs/specs/features/artifact-demo/work-items/shadow-new-work.md"
mkdir -p "$ARTIFACT_DELETE_ROOT/$(dirname "$ARTIFACT_DELETE_SPEC")"
printf '%s\n' '# Malformed new spec' 'Status: Bogus' \
  >"$ARTIFACT_DELETE_ROOT/$ARTIFACT_DELETE_SPEC"
printf '%s\n' '# Malformed new work' 'Status: Bogus' \
  >"$ARTIFACT_DELETE_ROOT/$ARTIFACT_DELETE_WORK"
printf '%s\n' '# Malformed new review' 'Status: Bogus' \
  >"$ARTIFACT_DELETE_ROOT/$ARTIFACT_DELETE_REVIEW"
printf '%s\n' 'noncanonical' \
  >"$ARTIFACT_DELETE_ROOT/$ARTIFACT_DELETE_NONCANONICAL"
git -C "$ARTIFACT_DELETE_ROOT" add \
  "$ARTIFACT_DELETE_SPEC" "$ARTIFACT_DELETE_REVIEW" \
  "$ARTIFACT_DELETE_WORK" "$ARTIFACT_DELETE_NONCANONICAL"
git -C "$ARTIFACT_DELETE_ROOT" commit -qm "commit malformed new lifecycle artifacts"
git -C "$ARTIFACT_DELETE_ROOT" rm -q \
  "$ARTIFACT_DELETE_SPEC" "$ARTIFACT_DELETE_REVIEW" \
  "$ARTIFACT_DELETE_WORK" "$ARTIFACT_DELETE_NONCANONICAL"
ARTIFACT_ROOT="$ARTIFACT_DELETE_ROOT"
ARTIFACT_BASE_REF="$ARTIFACT_DELETE_BASE"
assert_staged_deleted_spec_sources_rejected() {
  local output
  if output="$(run_all_specs 2>&1)"; then
    return 1
  fi
  grep -Fq "$ARTIFACT_DELETE_SPEC: committed or staged spec content" <<<"$output" \
    && grep -Fq "$ARTIFACT_DELETE_REVIEW: committed or staged review content" <<<"$output" \
    && grep -Fq "$ARTIFACT_DELETE_NONCANONICAL: non-canonical feature spec tree entry" <<<"$output"
}
expect_pass "committed malformed or noncanonical feature sources cannot hide behind staged deletion" \
  assert_staged_deleted_spec_sources_rejected
expect_fail "committed malformed new work cannot hide behind a staged deletion" \
  "$ARTIFACT_DELETE_WORK: committed work content" run_all_work_items

CONTROL_ROOT="$TMP_DIR/artifact-semantic-control-shadow"
prepare_artifact_root "$CONTROL_ROOT"
CONTROL_BASE="$(git -C "$CONTROL_ROOT" rev-parse HEAD)"
replace_artifact_text "$CONTROL_ROOT/docs/specs/templates/spec.template.md" \
  '# Spec: {{FEATURE_TITLE}}' '# Broken spec template'
replace_artifact_text "$CONTROL_ROOT/docs/specs/templates/review.template.md" \
  '# Review: {{FEATURE_TITLE}}' '# Broken review template'
replace_artifact_text "$CONTROL_ROOT/docs/specs/templates/work-item.template.md" \
  '# Work Item: {{WORK_TITLE}}' '# Broken work template'
replace_artifact_text "$CONTROL_ROOT/docs/rules/domains/README.md" \
  'Status: Proposed' 'Status: Broken'
CONTROL_DELETED_DOMAIN="docs/rules/domains/shadow-source.md"
printf '%s\n' '# Malformed domain shadow' 'Status: Broken' \
  >"$CONTROL_ROOT/$CONTROL_DELETED_DOMAIN"
CONTROL_PATHS=(
  docs/specs/templates/spec.template.md
  docs/specs/templates/review.template.md
  docs/specs/templates/work-item.template.md
  docs/rules/domains/README.md
)
git -C "$CONTROL_ROOT" add "${CONTROL_PATHS[@]}" "$CONTROL_DELETED_DOMAIN"
git -C "$CONTROL_ROOT" commit -qm "commit malformed semantic controls"
for control_path in "${CONTROL_PATHS[@]}"; do
  git -C "$CONTROL_ROOT" show "$CONTROL_BASE:$control_path" >"$CONTROL_ROOT/$control_path"
done
git -C "$CONTROL_ROOT" add "${CONTROL_PATHS[@]}"
git -C "$CONTROL_ROOT" rm -q "$CONTROL_DELETED_DOMAIN"
ARTIFACT_ROOT="$CONTROL_ROOT"
ARTIFACT_BASE_REF="$CONTROL_BASE"
ARTIFACT_PATHS="$TMP_DIR/artifact-semantic-control-shadow-paths.nul"

assert_spec_control_shadows_rejected() {
  local output
  if output="$(run_focused_specs 2>&1)"; then
    return 1
  fi
  grep -Fq 'docs/specs/templates/spec.template.md: committed or staged semantic control' <<<"$output" \
    && grep -Fq 'docs/specs/templates/review.template.md: committed or staged semantic control' <<<"$output" \
    && grep -Fq 'docs/rules/domains/README.md: committed or staged semantic control' <<<"$output" \
    && grep -Fq 'docs/rules/domains/shadow-source.md: committed or staged semantic control' <<<"$output"
}

write_nul "$ARTIFACT_PATHS" "$ARTIFACT_SPEC"
expect_pass "committed malformed, staged-valid or staged-deleted semantic controls cannot hide" \
  assert_spec_control_shadows_rejected
write_nul "$ARTIFACT_PATHS" "$ARTIFACT_WORK"
expect_fail "committed malformed work template cannot hide behind staged valid bytes" \
  "docs/specs/templates/work-item.template.md: committed work content" \
  run_focused_work_items

WORK_TEMPLATE_SYMLINK_ROOT="$TMP_DIR/artifact-work-template-symlink"
git clone -q --shared "$CONTROL_ROOT" "$WORK_TEMPLATE_SYMLINK_ROOT"
configure_fixture_git_identity "$WORK_TEMPLATE_SYMLINK_ROOT"
git -C "$WORK_TEMPLATE_SYMLINK_ROOT" checkout -q --detach "$CONTROL_BASE"
WORK_TEMPLATE_EXTERNAL="$TMP_DIR/external-valid-work-item.template.md"
cp "$WORK_TEMPLATE_SYMLINK_ROOT/docs/specs/templates/work-item.template.md" \
  "$WORK_TEMPLATE_EXTERNAL"
rm "$WORK_TEMPLATE_SYMLINK_ROOT/docs/specs/templates/work-item.template.md"
ln -s "$WORK_TEMPLATE_EXTERNAL" \
  "$WORK_TEMPLATE_SYMLINK_ROOT/docs/specs/templates/work-item.template.md"
ARTIFACT_ROOT="$WORK_TEMPLATE_SYMLINK_ROOT"
ARTIFACT_BASE_REF="$CONTROL_BASE"
write_nul "$ARTIFACT_PATHS" "$ARTIFACT_WORK"
expect_fail "work template symlink cannot redirect semantic validation outside the candidate" \
  "template must be a non-executable regular file" run_focused_work_items

REVIEWED_ROOT="$TMP_DIR/artifact-reviewed-opacity"
prepare_artifact_root "$REVIEWED_ROOT"
mkdir -p "$REVIEWED_ROOT/docs/specs/features/field-like-reviewed"
REVIEWED_PATH="docs/specs/features/field-like-reviewed/spec.md"
printf '%s\n' \
  '# Spec: Field-like reviewed history' \
  '' \
  'Status: Reviewed' \
  '' \
  '## Historical Notes' \
  '' \
  'Status: historical body example' \
  >"$REVIEWED_ROOT/$REVIEWED_PATH"
git -C "$REVIEWED_ROOT" add "$REVIEWED_PATH"
git -C "$REVIEWED_ROOT" commit -qm "add reviewed field-like fixture"
REVIEWED_BASE="$(git -C "$REVIEWED_ROOT" rev-parse HEAD)"
run_reviewed_specs() {
  PINPOP_ROOT_DIR="$REVIEWED_ROOT" \
  PINPOP_BASE_REF="$REVIEWED_BASE" \
  PINPOP_SKIP_BASE_REVIEWED=1 \
    bash "$ROOT_DIR/scripts/harness/validate-specs.sh"
}
expect_pass "Reviewed status is read from metadata despite a field-like body line" \
  run_reviewed_specs
replace_artifact_text "$REVIEWED_ROOT/$REVIEWED_PATH" \
  'Status: historical body example' 'Status: mutated historical body example'
expect_fail "field-like Reviewed body mutation remains opaque and immutable" \
  "base-Reviewed feature tree is immutable" run_reviewed_specs
git -C "$REVIEWED_ROOT" add "$REVIEWED_PATH"
git -C "$REVIEWED_ROOT" show "$REVIEWED_BASE:$REVIEWED_PATH" >"$REVIEWED_ROOT/$REVIEWED_PATH"
expect_fail "staged Reviewed mutation cannot hide behind base-looking worktree bytes" \
  "base-Reviewed feature tree is immutable" run_reviewed_specs
git -C "$REVIEWED_ROOT" commit -qm "commit hidden reviewed mutation"
git -C "$REVIEWED_ROOT" show "$REVIEWED_BASE:$REVIEWED_PATH" >"$REVIEWED_ROOT/$REVIEWED_PATH"
git -C "$REVIEWED_ROOT" add "$REVIEWED_PATH"
expect_fail "committed Reviewed mutation cannot hide behind a staged base snapshot" \
  "base-Reviewed feature tree is immutable" run_reviewed_specs

FENCED_ROOT="$TMP_DIR/artifact-fenced-work-items"
prepare_artifact_root "$FENCED_ROOT"
ARTIFACT_ROOT="$FENCED_ROOT"
ARTIFACT_BASE_REF="$(git -C "$FENCED_ROOT" rev-parse HEAD)"
ARTIFACT_PATHS="$TMP_DIR/artifact-fenced-work-items-paths.nul"
write_nul "$ARTIFACT_PATHS" "$ARTIFACT_SPEC" "$ARTIFACT_WORK"
replace_artifact_text "$ARTIFACT_ROOT/$ARTIFACT_SPEC" \
  $'## Work Items\n\n- `demo-work`' \
  $'```md\n## Work Items\n\n- `demo-work`\n```\n\n## Work Items\n\n- `nonexistent-work`'
expect_fail "fenced Work Items example cannot mask the actual work graph" \
  "Work Items must declare every work file exactly once" run_focused_work_items

REVIEW_SHADOW_PATH="docs/specs/features/artifact-demo/review.md"
REVIEW_SHADOW_ROOT="$TMP_DIR/artifact-review-shadow"
prepare_artifact_root "$REVIEW_SHADOW_ROOT" reviewed
REVIEW_SHADOW_BASE="$(git -C "$REVIEW_SHADOW_ROOT" rev-parse HEAD^1)"
ARTIFACT_ROOT="$REVIEW_SHADOW_ROOT"
ARTIFACT_BASE_REF="$REVIEW_SHADOW_BASE"
ARTIFACT_PATHS="$TMP_DIR/artifact-review-shadow-paths.nul"
write_nul "$ARTIFACT_PATHS" "$REVIEW_SHADOW_PATH"
cp "$ARTIFACT_ROOT/$REVIEW_SHADOW_PATH" "$TMP_DIR/review-shadow-pass-snapshot"
replace_artifact_text "$ARTIFACT_ROOT/$REVIEW_SHADOW_PATH" 'Result: Pass' 'Result: Fail'
git -C "$ARTIFACT_ROOT" add "$REVIEW_SHADOW_PATH"
cp "$TMP_DIR/review-shadow-pass-snapshot" "$ARTIFACT_ROOT/$REVIEW_SHADOW_PATH"
expect_fail "staged review result cannot hide behind a valid worktree review" \
  "committed or staged review content must match its worktree snapshot" run_focused_specs

DECLARATION_ROOT="$TMP_DIR/artifact-validation-declaration"
prepare_artifact_root "$DECLARATION_ROOT"
ARTIFACT_ROOT="$DECLARATION_ROOT"
ARTIFACT_BASE_REF="$(git -C "$DECLARATION_ROOT" rev-parse HEAD)"
ARTIFACT_PATHS="$TMP_DIR/artifact-validation-declaration-paths.nul"
write_nul "$ARTIFACT_PATHS" "$ARTIFACT_SPEC" "$ARTIFACT_WORK"
expect_pass "spec schema accepts a complete validation declaration with the existing work graph" run_focused_specs
expect_pass "work schema shares the parent validation declaration parser" run_focused_work_items
replace_artifact_text "$ARTIFACT_ROOT/$ARTIFACT_SPEC" \
  '| closure | N/A | harness |' '| closure | N/A | injected-command |'
expect_fail "spec schema rejects an injected validation target" \
  'validation targets must be a sorted unique closed CSV' run_focused_specs
expect_fail "work schema rejects the same injected parent target" \
  'validation targets must be a sorted unique closed CSV' run_focused_work_items

expect_pass "document impact validates exact upstream D with real spec and Work consumers" \
  node "$ROOT_DIR/scripts/harness/tests/document-impact-integration.mjs" "$ROOT_DIR" "$TMP_DIR/document-impact-integration"
