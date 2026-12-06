#!/usr/bin/env bash

LEGACY_CHECK="$ROOT_DIR/scripts/harness/legacy-compatibility.mjs"
LEGACY_ROOT="$TMP_DIR/legacy-root"
init_repo "$LEGACY_ROOT"
mkdir -p "$LEGACY_ROOT/docs/specs/features/demo/work-items"
legacy_path="docs/specs/features/demo/work-items/work.md"
printf '%s\n' \
  '# Work Item: Demo' \
  'Status: Planned' \
  '## Verification Plan' \
  '- Freshness mode: historical compatibility' \
  '- ordinary command' \
  '## Verification Digest' \
  'Path: old' \
  'Entry: old' \
  '## Verification Results' \
  'Result: Pending' >"$LEGACY_ROOT/$legacy_path"
commit_all "$LEGACY_ROOT" "legacy base"
LEGACY_BASE="$(git -C "$LEGACY_ROOT" rev-parse HEAD)"

run_legacy() {
  node "$LEGACY_CHECK" "$LEGACY_ROOT" "$LEGACY_BASE" "$1"
}

expect_pass "base-existing legacy records pass unchanged" run_legacy "$legacy_path"
sed -i.bak 's/Status: Planned/Status: Implemented/' "$LEGACY_ROOT/$legacy_path"
rm "$LEGACY_ROOT/$legacy_path.bak"
expect_pass "normal lifecycle fields can change around inert legacy bytes" run_legacy "$legacy_path"

sed -i.bak 's/Entry: old/Entry: changed/' "$LEGACY_ROOT/$legacy_path"
rm "$LEGACY_ROOT/$legacy_path.bak"
expect_fail "legacy record edits fail" "byte-identical" run_legacy "$legacy_path"
git -C "$LEGACY_ROOT" restore "$legacy_path"

sed -i.bak '/Entry: old/d' "$LEGACY_ROOT/$legacy_path"
rm "$LEGACY_ROOT/$legacy_path.bak"
expect_fail "legacy record deletion fails" "byte-identical" run_legacy "$legacy_path"
git -C "$LEGACY_ROOT" restore "$legacy_path"

node - "$LEGACY_ROOT/$legacy_path" <<'JS'
const fs = require('fs');
const path = process.argv[2];
const source = fs.readFileSync(path, 'utf8');
const before = '## Verification Plan\n- Freshness mode: historical compatibility\n- ordinary command\n## Verification Digest\nPath: old\nEntry: old\n';
const after = '## Verification Digest\nPath: old\nEntry: old\n## Verification Plan\n- Freshness mode: historical compatibility\n- ordinary command\n';
fs.writeFileSync(path, source.replace(before, after));
JS
expect_fail "legacy record reordering fails" "byte-identical" run_legacy "$legacy_path"
git -C "$LEGACY_ROOT" restore "$legacy_path"

printf '%s\n' '# Work Item: New' 'Status: Planned' '## Verification Plan' '- normal' >"$LEGACY_ROOT/docs/specs/features/demo/work-items/new.md"
expect_pass "new artifact without a legacy record passes" run_legacy docs/specs/features/demo/work-items/new.md
printf '%s\n' '## Projected Evidence' 'old' >>"$LEGACY_ROOT/docs/specs/features/demo/work-items/new.md"
expect_fail "new artifact cannot introduce a legacy record" "byte-identical" run_legacy docs/specs/features/demo/work-items/new.md

git -C "$LEGACY_ROOT" restore "$legacy_path"
printf '%s\n' '## Scope Amendments' 'old' >>"$LEGACY_ROOT/$legacy_path"
expect_fail "base artifact cannot add another legacy section" "byte-identical" run_legacy "$legacy_path"
