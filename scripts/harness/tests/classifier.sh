#!/usr/bin/env bash

CLASSIFIER="$ROOT_DIR/scripts/harness/classify-changes.sh"

classify_case() {
  local name="$1"
  local expected_mode="$2"
  local expected_breadth="$3"
  local expected_surfaces="$4"
  local expected_profiles="$5"
  shift 5
  local dir="$TMP_DIR/classifier-$name"
  mkdir -p "$dir"
  write_nul "$dir/paths.nul" "$@"
  bash "$CLASSIFIER" "$dir/paths.nul" "$dir/surfaces" "$dir/profiles" "$dir/mode" "$dir/breadth"
  node "$ROOT_DIR/scripts/harness/validate-classifier-output.mjs" \
    "$dir/surfaces" "$dir/profiles" "$dir/mode" "$dir/breadth"
  assert_text "$expected_mode" "$(tr -d '\n' <"$dir/mode")"
  assert_text "$expected_breadth" "$(tr -d '\n' <"$dir/breadth")"
  assert_text "$expected_surfaces" "$(<"$dir/surfaces")"
  assert_text "$expected_profiles" "$(<"$dir/profiles")"
}

expect_pass "classifier selects quick for an empty candidate" classify_case empty quick none "" ""
expect_pass "classifier selects quick for noncontract docs" classify_case docs quick none "" "" docs/architecture/proposals/local.md
expect_pass "classifier selects Web focused profile" classify_case web scoped focused web web-v1 frontend/apps/web/src/a.ts
expect_pass "classifier selects Native focused profile" classify_case native scoped focused native native-v1 frontend/apps/native/src/a.ts
expect_pass "small Native app composition retains runtime checks" classify_case native-app scoped focused native native-v1 frontend/apps/native/App.tsx frontend/apps/native/global.css
expect_pass "small Design System retains Frontend baseline" classify_case design-system scoped focused shared shared-v1 frontend/packages/design-system/src/tokens.ts
expect_pass "small Web plus docs retains Web baseline" classify_case web-docs scoped focused web web-v1 README.md frontend/apps/web/src/ui.tsx
expect_pass "Backend test source starts focused" classify_case backend-test scoped focused backend backend-v2 backend/src/test/java/com/pinpop/demo/ATest.java
expect_pass "Backend main source selects Backend aggregate" classify_case backend-main scoped aggregate backend backend-v2 backend/src/main/A.java
expect_pass "focused Shared preserves Web commands" classify_case shared scoped focused $'shared\nweb' $'shared-v2\nweb-v1' frontend/apps/web/src/a.ts frontend/packages/shared/src/a.ts
expect_pass "active lifecycle artifact is scoped without application" classify_case artifact scoped none "" "" docs/specs/features/demo/spec.md
expect_pass "execution artifact is scoped without application" classify_case execution scoped none "" "" docs/executions/demo/run.md
expect_pass "harness test is full control without application" classify_case harness full none repository "" scripts/harness/tests/example.sh
expect_pass "lifecycle template is full control without application" classify_case template full none repository "" docs/specs/templates/spec.template.md
expect_pass "noncanonical spec-tree path defers to exact content registration" classify_case spec-unknown scoped none repository "" docs/specs/features/demo/evil.md
expect_pass "execution template is full control without application" classify_case execution-template full none repository "" docs/executions/execution.template.md
expect_pass "workspace manifest defers to exact content registration" classify_case workspace scoped none repository "" frontend/apps/web/package.json
expect_pass "Node version defers to exact content registration" classify_case node-version scoped none repository "" .nvmrc
expect_pass "infrastructure defers to exact content registration" classify_case infra scoped none infra "" .github/workflows/check.yml
expect_pass "top-level migration directory defers to exact content registration" classify_case migration scoped none infra "" migrations/V1.sql
expect_pass "backend migration directory defers to exact content registration" classify_case backend-migration scoped none infra "" backend/migrations/V1.sql
expect_pass "nested deploy script directory defers to exact content registration" classify_case deploy-script-descendant scoped none infra "" scripts/deploy-production/steps/apply.sh
expect_pass "nested migrate script directory defers to exact content registration" classify_case migrate-script-descendant scoped none infra "" tools/scripts/migrate-data/steps/apply.sh
expect_pass "Backend surface rule preserves full depth without application" classify_case backend-rule full none backend "" docs/rules/surfaces/backend.md
expect_pass "Web surface rule preserves full depth without application" classify_case web-rule full none web "" docs/rules/surfaces/web.md
expect_pass "Native surface rule preserves full depth without application" classify_case native-rule full none native "" docs/rules/surfaces/native.md
expect_pass "Shared surface rule preserves full depth without application" classify_case shared-rule full none shared "" docs/rules/surfaces/shared.md
expect_pass "Infra surface rule preserves full depth without application" classify_case infra-rule full none infra "" docs/rules/surfaces/infra.md
expect_pass "control and Web keep full depth with focused breadth" classify_case control-web full focused $'repository\nweb' web-v1 frontend/apps/web/src/a.ts scripts/harness/tests/example.sh
expect_pass "unknown preserves Web pending registration" classify_case unknown-web scoped focused $'repository\nweb' web-v1 frontend/apps/web/src/a.ts unexpected.bin
expect_pass "Backend aggregate preserves a Web profile" classify_case backend-web scoped aggregate $'backend\nweb' $'backend-v2\nweb-v1' backend/src/main/A.java frontend/apps/web/src/a.ts
expect_pass "unknown path defers to exact content registration" classify_case unknown scoped none repository "" unexpected.bin
expect_pass "leading UTF-8 BOM path defers to exact content registration" \
  classify_case leading-bom scoped none repository "" \
  $'\357\273\277backend/src/test/java/com/pinpop/demo/MirrorTest.java'

malformed="$TMP_DIR/classifier-malformed"
mkdir -p "$malformed"
printf '%s\n' frontend/apps/web/src/a.ts >"$malformed/paths"
expect_fail "classifier rejects newline-delimited input" "must be NUL terminated" \
  bash "$CLASSIFIER" "$malformed/paths" "$malformed/s" "$malformed/p" "$malformed/m" "$malformed/b"
write_nul "$malformed/paths" z.txt a.txt
expect_fail "classifier rejects unsorted input" "sorted and unique" \
  bash "$CLASSIFIER" "$malformed/paths" "$malformed/s" "$malformed/p" "$malformed/m" "$malformed/b"
write_nul "$malformed/paths" a.txt a.txt
expect_fail "classifier rejects duplicate input" "sorted and unique" \
  bash "$CLASSIFIER" "$malformed/paths" "$malformed/s" "$malformed/p" "$malformed/m" "$malformed/b"
expect_fail "classifier rejects an invalid CLI" "usage:" bash "$CLASSIFIER"
