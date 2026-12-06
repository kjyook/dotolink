#!/usr/bin/env bash

BACKEND_SELECTOR="$ROOT_DIR/scripts/harness/select-backend-checks.mjs"

prepare_backend_fixture() {
  local name="$1"
  BACKEND_ROOT="$TMP_DIR/backend-selection-$name"
  BACKEND_OUTPUT="$TMP_DIR/backend-selection-$name-output"
  init_repo "$BACKEND_ROOT"
  mkdir -p "$BACKEND_OUTPUT"
  printf '%s\n' '# Backend selector fixture' >"$BACKEND_ROOT/README.md"
  commit_all "$BACKEND_ROOT" "create Backend selector fixture"
  BACKEND_BASE="$(git -C "$BACKEND_ROOT" rev-parse HEAD)"
}

set_backend_base() {
  commit_all "$BACKEND_ROOT" "establish Backend selector base"
  BACKEND_BASE="$(git -C "$BACKEND_ROOT" rev-parse HEAD)"
}

write_backend_class() {
  local relative="$1" package_name="$2" class_name="$3" body="${4:-}"
  mkdir -p "$BACKEND_ROOT/$(dirname "$relative")"
  printf 'package %s;\n\nclass %s {\n%s\n}\n' \
    "$package_name" "$class_name" "$body" >"$BACKEND_ROOT/$relative"
}

write_backend_public_class() {
  local relative="$1" package_name="$2" class_name="$3"
  mkdir -p "$BACKEND_ROOT/$(dirname "$relative")"
  printf 'package %s;\n\npublic class %s {}\n' \
    "$package_name" "$class_name" >"$BACKEND_ROOT/$relative"
}

freeze_backend_datasets() {
  git -C "$BACKEND_ROOT" diff --no-ext-diff --no-textconv --no-renames \
    --name-only -z "$BACKEND_BASE"..HEAD -- >"$BACKEND_OUTPUT/committed.nul"
  git -C "$BACKEND_ROOT" diff --cached --no-ext-diff --no-textconv --no-renames \
    --name-only -z HEAD -- >"$BACKEND_OUTPUT/staged.nul"
  git -C "$BACKEND_ROOT" diff --no-ext-diff --no-textconv --no-renames \
    --name-only -z -- >"$BACKEND_OUTPUT/unstaged.nul"
  git -C "$BACKEND_ROOT" ls-files --others --exclude-standard -z -- \
    >"$BACKEND_OUTPUT/untracked.nul"
  node - "$BACKEND_OUTPUT/paths.nul" \
    "$BACKEND_OUTPUT/committed.nul" "$BACKEND_OUTPUT/staged.nul" \
    "$BACKEND_OUTPUT/unstaged.nul" "$BACKEND_OUTPUT/untracked.nul" <<'JS'
const fs = require('fs');
const [output, ...inputs] = process.argv.slice(2);
const values = new Map();
for (const input of inputs) {
  const raw = fs.readFileSync(input);
  if (raw.length > 0 && raw[raw.length - 1] !== 0) process.exit(1);
  let start = 0;
  for (let index = 0; index < raw.length; index += 1) {
    if (raw[index] !== 0) continue;
    const value = raw.subarray(start, index);
    if (value.length === 0) process.exit(1);
    values.set(value.toString('hex'), Buffer.from(value));
    start = index + 1;
  }
}
const sorted = [...values.values()].sort(Buffer.compare);
fs.writeFileSync(output, sorted.length === 0
  ? Buffer.alloc(0)
  : Buffer.concat(sorted.flatMap((value) => [value, Buffer.from([0])])));
JS
}

snapshot_backend_auxiliary() {
  node - "$BACKEND_ROOT" "$BACKEND_OUTPUT/seeds.nul" "$BACKEND_OUTPUT/auxiliary.nul" <<'JS'
const fs = require('fs');
const [root, seedsFile, output] = process.argv.slice(2);
const raw = fs.readFileSync(seedsFile);
if (raw.length > 0 && raw[raw.length - 1] !== 0) process.exit(1);
const fields = [];
let start = 0;
for (let index = 0; index < raw.length; index += 1) {
  if (raw[index] !== 0) continue;
  fields.push(raw.subarray(start, index));
  start = index + 1;
}
if (fields.length % 4 !== 0) process.exit(1);
const directories = [...new Set(fields.filter((_, index) => index % 4 === 0).map((value) => value.toString('utf8')))].sort();
const paths = [];
for (const directory of directories) {
  let names;
  try { names = fs.readdirSync(`${root}/${directory}`); }
  catch { process.exit(1); }
  for (const name of names.sort()) {
    if (!/(?:Test|Tests)\.java$/.test(name)) continue;
    paths.push(`${directory}/${name}`);
    if (paths.length > 32) break;
  }
  if (paths.length > 32) break;
}
const records = [];
for (const path of paths.sort()) {
  let type = 'missing';
  let content = '';
  try {
    const stat = fs.lstatSync(`${root}/${path}`);
    if (!stat.isFile()) type = 'nonregular';
    else if (stat.size > 1024 * 1024) type = 'oversized';
    else { type = 'regular'; content = fs.readFileSync(`${root}/${path}`).toString('base64'); }
  } catch {}
  records.push(Buffer.from(path), Buffer.from(type), Buffer.from(content));
}
fs.writeFileSync(output, records.length === 0
  ? Buffer.alloc(0)
  : Buffer.concat(records.flatMap((value) => [value, Buffer.from([0])])));
JS
}

prepare_backend_from_frozen_datasets() {
  printf 'focused\n' >"$BACKEND_OUTPUT/input-breadth"
  node "$BACKEND_SELECTOR" prepare "$BACKEND_ROOT" "$BACKEND_OUTPUT/paths.nul" \
    "$BACKEND_OUTPUT/committed.nul" "$BACKEND_OUTPUT/staged.nul" \
    "$BACKEND_OUTPUT/unstaged.nul" "$BACKEND_OUTPUT/untracked.nul" \
    "$BACKEND_OUTPUT/input-breadth" "$BACKEND_OUTPUT/prepared-breadth" \
    "$BACKEND_OUTPUT/changed-selectors" "$BACKEND_OUTPUT/seeds.nul"
}

run_backend_selection() {
  freeze_backend_datasets
  prepare_backend_from_frozen_datasets
  snapshot_backend_auxiliary
  node "$BACKEND_SELECTOR" select "$BACKEND_OUTPUT/prepared-breadth" \
    "$BACKEND_OUTPUT/changed-selectors" "$BACKEND_OUTPUT/seeds.nul" \
    "$BACKEND_OUTPUT/auxiliary.nul" "$BACKEND_OUTPUT/final-breadth" \
    "$BACKEND_OUTPUT/final-selectors"
}

assert_backend_selection() {
  local expected_breadth="$1" expected_selectors="$2"
  assert_text "$expected_breadth" "$(tr -d '\n' <"$BACKEND_OUTPUT/final-breadth")"
  assert_text "$expected_selectors" "$(<"$BACKEND_OUTPUT/final-selectors")"
}

BACKEND_PACKAGE=com.pinpop.placeresolution.livecalibration
BACKEND_DIRECTORY=backend/src/test/java/com/pinpop/placeresolution/livecalibration

prepare_backend_fixture committed-test
write_backend_class "$BACKEND_DIRECTORY/CommittedTest.java" "$BACKEND_PACKAGE" CommittedTest
commit_all "$BACKEND_ROOT" "add committed Backend test"
expect_pass "committed filename-matching package-private test is focused" run_backend_selection
expect_pass "committed test derives one exact class selector" \
  assert_backend_selection focused "$BACKEND_PACKAGE.CommittedTest"

prepare_backend_fixture staged-test
write_backend_class "$BACKEND_DIRECTORY/StagedTest.java" "$BACKEND_PACKAGE" StagedTest
git -C "$BACKEND_ROOT" add "$BACKEND_DIRECTORY/StagedTest.java"
expect_pass "staged filename-matching package-private test is focused" run_backend_selection
expect_pass "staged test derives one exact class selector" \
  assert_backend_selection focused "$BACKEND_PACKAGE.StagedTest"

prepare_backend_fixture unstaged-test
write_backend_class "$BACKEND_DIRECTORY/UnstagedTest.java" "$BACKEND_PACKAGE" UnstagedTest
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/UnstagedTest.java" "$BACKEND_PACKAGE" UnstagedTest '  int changed = 1;'
expect_pass "unstaged filename-matching package-private test is focused" run_backend_selection
expect_pass "unstaged test derives one exact class selector" \
  assert_backend_selection focused "$BACKEND_PACKAGE.UnstagedTest"

prepare_backend_fixture untracked-test
write_backend_class "$BACKEND_DIRECTORY/UntrackedTests.java" "$BACKEND_PACKAGE" UntrackedTests
expect_pass "untracked filename-matching package-private test is focused" run_backend_selection
expect_pass "untracked test derives one exact class selector" \
  assert_backend_selection focused "$BACKEND_PACKAGE.UntrackedTests"

prepare_backend_fixture incomplete-source-membership
write_backend_class "$BACKEND_DIRECTORY/MembershipTest.java" "$BACKEND_PACKAGE" MembershipTest
commit_all "$BACKEND_ROOT" "add committed membership fixture"
freeze_backend_datasets
: >"$BACKEND_OUTPUT/committed.nul"
expect_fail "selector rejects a membership set whose union omits a changed path" \
  "exact changed-path union" prepare_backend_from_frozen_datasets

prepare_backend_fixture issue-461
write_backend_class "$BACKEND_DIRECTORY/LiveCalibrationCompositionTest.java" "$BACKEND_PACKAGE" \
  LiveCalibrationCompositionTest $'  LiveCalibrationCoordinator coordinator;\n  String label = "카페-%02d";'
write_backend_class "$BACKEND_DIRECTORY/LiveCalibrationLauncherOutputCaptureRecoveryTest.java" "$BACKEND_PACKAGE" \
  LiveCalibrationLauncherOutputCaptureRecoveryTest '  LiveProviderTimingCalibrationMain launcher;'
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/LiveCalibrationCoordinator.java" "$BACKEND_PACKAGE" LiveCalibrationCoordinator
write_backend_class "$BACKEND_DIRECTORY/LiveCalibrationCoordinatorTest.java" "$BACKEND_PACKAGE" \
  LiveCalibrationCoordinatorTest '  LiveCalibrationCoordinator coordinator;'
expect_pass "paired helper freezes same-package direct-test candidates" run_backend_selection
expect_pass "Issue 461 fixture selects only Composition and Coordinator tests" \
  assert_backend_selection focused $'com.pinpop.placeresolution.livecalibration.LiveCalibrationCompositionTest\ncom.pinpop.placeresolution.livecalibration.LiveCalibrationCoordinatorTest'

prepare_backend_fixture residual-boundary
write_backend_class "$BACKEND_DIRECTORY/ProtocolConsumer.java" "$BACKEND_PACKAGE" \
  ProtocolConsumer '  LiveCalibrationProtocol protocol;'
write_backend_class "$BACKEND_DIRECTORY/IndirectReportTest.java" "$BACKEND_PACKAGE" \
  IndirectReportTest '  ProtocolConsumer consumer;'
mkdir -p "$BACKEND_ROOT/backend/src/test/java/com/pinpop/other"
printf 'package com.pinpop.other;\nclass CrossPackageTest { %s.LiveCalibrationProtocol protocol; }\n' \
  "$BACKEND_PACKAGE" >"$BACKEND_ROOT/backend/src/test/java/com/pinpop/other/CrossPackageTest.java"
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/LiveCalibrationProtocol.java" "$BACKEND_PACKAGE" LiveCalibrationProtocol
write_backend_class "$BACKEND_DIRECTORY/LiveCalibrationProtocolTest.java" "$BACKEND_PACKAGE" \
  LiveCalibrationProtocolTest '  LiveCalibrationProtocol protocol;'
expect_pass "eligible helper ignores non-test cross-package and indirect completeness" run_backend_selection
expect_pass "residual boundary keeps only the exact paired test" \
  assert_backend_selection focused "$BACKEND_PACKAGE.LiveCalibrationProtocolTest"

prepare_backend_fixture literal-only
write_backend_class "$BACKEND_DIRECTORY/LiteralReferenceTest.java" "$BACKEND_PACKAGE" LiteralReferenceTest \
  $'  // HelperOnly 카페\n  String text = "HelperOnly 카페";\n  char first = \'한\';\n  String block = """\n      HelperOnly 카페\n      """;'
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/HelperOnly.java" "$BACKEND_PACKAGE" HelperOnly
write_backend_class "$BACKEND_DIRECTORY/HelperOnlyTest.java" "$BACKEND_PACKAGE" HelperOnlyTest \
  '  HelperOnly helper;'
expect_pass "comment string char and text-block tokens are ignored" run_backend_selection
expect_pass "literal-only reference does not add a consumer selector" \
  assert_backend_selection focused "$BACKEND_PACKAGE.HelperOnlyTest"

prepare_backend_fixture non-ascii-identifier
write_backend_class "$BACKEND_DIRECTORY/NonAsciiIdentifierTest.java" "$BACKEND_PACKAGE" \
  NonAsciiIdentifierTest '  int 카페 = 1;'
expect_pass "non-ASCII Java identifier is evaluated conservatively" run_backend_selection
expect_pass "non-ASCII Java identifier promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture malformed-utf8
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf 'package %s;\nclass MalformedUtf8Test { String value = "\377"; }\n' \
  "$BACKEND_PACKAGE" >"$BACKEND_ROOT/$BACKEND_DIRECTORY/MalformedUtf8Test.java"
expect_pass "malformed UTF-8 Backend source is evaluated conservatively" run_backend_selection
expect_pass "malformed UTF-8 Backend source promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture utf8-bom-changed-seed
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf '\357\273\277package %s;\nclass BomSeedTest {}\n' \
  "$BACKEND_PACKAGE" >"$BACKEND_ROOT/$BACKEND_DIRECTORY/BomSeedTest.java"
expect_pass "UTF-8 BOM in a changed test seed is evaluated conservatively" run_backend_selection
expect_pass "UTF-8 BOM in a changed test seed promotes to aggregate" \
  assert_backend_selection aggregate ""

prepare_backend_fixture utf8-bom-auxiliary
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf '\357\273\277package %s;\nclass BomConsumerTest { BomHelper helper; }\n' \
  "$BACKEND_PACKAGE" >"$BACKEND_ROOT/$BACKEND_DIRECTORY/BomConsumerTest.java"
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/BomHelper.java" "$BACKEND_PACKAGE" BomHelper
write_backend_class "$BACKEND_DIRECTORY/BomHelperTest.java" "$BACKEND_PACKAGE" \
  BomHelperTest '  BomHelper helper;'
expect_pass "UTF-8 BOM in an auxiliary consumer is evaluated conservatively" run_backend_selection
expect_pass "UTF-8 BOM in an auxiliary consumer promotes to aggregate" \
  assert_backend_selection aggregate ""

prepare_backend_fixture carriage-return-consumer
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf 'package %s;\rclass CarriageConsumerTest {\r  // comment\r  CarriageHelper helper;\r}\r' \
  "$BACKEND_PACKAGE" >"$BACKEND_ROOT/$BACKEND_DIRECTORY/CarriageConsumerTest.java"
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/CarriageHelper.java" "$BACKEND_PACKAGE" CarriageHelper
write_backend_class "$BACKEND_DIRECTORY/CarriageHelperTest.java" "$BACKEND_PACKAGE" \
  CarriageHelperTest '  CarriageHelper helper;'
expect_pass "standalone carriage return terminates a direct-consumer line comment" run_backend_selection
expect_pass "CR-only direct consumer is included in focused selectors" \
  assert_backend_selection focused $'com.pinpop.placeresolution.livecalibration.CarriageConsumerTest\ncom.pinpop.placeresolution.livecalibration.CarriageHelperTest'

prepare_backend_fixture class-header-consumer
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf 'package %s;\nclass HeaderConsumerTest extends HeaderHelper {}\n' \
  "$BACKEND_PACKAGE" >"$BACKEND_ROOT/$BACKEND_DIRECTORY/HeaderConsumerTest.java"
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/HeaderHelper.java" "$BACKEND_PACKAGE" HeaderHelper
write_backend_class "$BACKEND_DIRECTORY/HeaderHelperTest.java" "$BACKEND_PACKAGE" \
  HeaderHelperTest '  HeaderHelper helper;'
expect_pass "same-package class-header helper reference is evaluated" run_backend_selection
expect_pass "extends reference adds the unchanged direct test consumer" \
  assert_backend_selection focused $'com.pinpop.placeresolution.livecalibration.HeaderConsumerTest\ncom.pinpop.placeresolution.livecalibration.HeaderHelperTest'

prepare_backend_fixture static-import-consumer
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf 'package %s;\nimport static %s.StaticImportHelper.factory;\nclass StaticImportConsumerTest { void use() { factory(); } }\n' \
  "$BACKEND_PACKAGE" "$BACKEND_PACKAGE" \
  >"$BACKEND_ROOT/$BACKEND_DIRECTORY/StaticImportConsumerTest.java"
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/StaticImportHelper.java" "$BACKEND_PACKAGE" \
  StaticImportHelper '  static Object factory() { return null; }'
write_backend_class "$BACKEND_DIRECTORY/StaticImportHelperTest.java" "$BACKEND_PACKAGE" \
  StaticImportHelperTest '  StaticImportHelper helper;'
expect_pass "same-package static import helper reference is evaluated" run_backend_selection
expect_pass "static import adds the unchanged direct test consumer" \
  assert_backend_selection focused $'com.pinpop.placeresolution.livecalibration.StaticImportConsumerTest\ncom.pinpop.placeresolution.livecalibration.StaticImportHelperTest'

prepare_backend_fixture class-literal-adjacency
write_backend_class "$BACKEND_DIRECTORY/ClassLiteralConsumerTest.java" "$BACKEND_PACKAGE" \
  ClassLiteralConsumerTest $'  Object kind = Other.class;\n  ClassLiteralHelper helper;'
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/ClassLiteralHelper.java" "$BACKEND_PACKAGE" ClassLiteralHelper
write_backend_class "$BACKEND_DIRECTORY/ClassLiteralHelperTest.java" "$BACKEND_PACKAGE" \
  ClassLiteralHelperTest '  ClassLiteralHelper helper;'
expect_pass "class literal before a helper token remains a direct reference" run_backend_selection
expect_pass "punctuation-aware scan includes the helper consumer" \
  assert_backend_selection focused $'com.pinpop.placeresolution.livecalibration.ClassLiteralConsumerTest\ncom.pinpop.placeresolution.livecalibration.ClassLiteralHelperTest'

prepare_backend_fixture comma-separated-class-literals
write_backend_class "$BACKEND_DIRECTORY/PunctuationConsumerTest.java" "$BACKEND_PACKAGE" \
  PunctuationConsumerTest '  Object[] types = { Other.class, Helper.class };'
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/Helper.java" "$BACKEND_PACKAGE" Helper
write_backend_class "$BACKEND_DIRECTORY/HelperTest.java" "$BACKEND_PACKAGE" \
  HelperTest '  Helper helper;'
expect_pass "comma-separated class literals preserve the later helper reference" run_backend_selection
expect_pass "comma-separated direct consumer is included in focused selectors" \
  assert_backend_selection focused $'com.pinpop.placeresolution.livecalibration.HelperTest\ncom.pinpop.placeresolution.livecalibration.PunctuationConsumerTest'

prepare_backend_fixture operator-separated-class-literals
write_backend_class "$BACKEND_DIRECTORY/OperatorConsumerTest.java" "$BACKEND_PACKAGE" \
  OperatorConsumerTest '  boolean same = Other.class == OperatorHelper.class;'
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/OperatorHelper.java" "$BACKEND_PACKAGE" OperatorHelper
write_backend_class "$BACKEND_DIRECTORY/OperatorHelperTest.java" "$BACKEND_PACKAGE" \
  OperatorHelperTest '  OperatorHelper helper;'
expect_pass "operator-separated class literals preserve the later helper reference" run_backend_selection
expect_pass "operator-separated direct consumer is included in focused selectors" \
  assert_backend_selection focused $'com.pinpop.placeresolution.livecalibration.OperatorConsumerTest\ncom.pinpop.placeresolution.livecalibration.OperatorHelperTest'

prepare_backend_fixture nested-declaration-name
write_backend_class "$BACKEND_DIRECTORY/DeclarationConsumerTest.java" "$BACKEND_PACKAGE" \
  DeclarationConsumerTest '  static class DeclarationHelper {}'
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/DeclarationHelper.java" "$BACKEND_PACKAGE" DeclarationHelper
write_backend_class "$BACKEND_DIRECTORY/DeclarationHelperTest.java" "$BACKEND_PACKAGE" \
  DeclarationHelperTest '  DeclarationHelper helper;'
expect_pass "nested declaration name is distinguished from a direct helper reference" run_backend_selection
expect_pass "declaration-only consumer is excluded from focused selectors" \
  assert_backend_selection focused "$BACKEND_PACKAGE.DeclarationHelperTest"

prepare_backend_fixture malformed-staged-shadow
write_backend_class "$BACKEND_DIRECTORY/ShadowTest.java" "$BACKEND_PACKAGE" WrongName
git -C "$BACKEND_ROOT" add "$BACKEND_DIRECTORY/ShadowTest.java"
write_backend_class "$BACKEND_DIRECTORY/ShadowTest.java" "$BACKEND_PACKAGE" ShadowTest
expect_pass "source-aware selection inspects malformed staged bytes hidden by unstaged bytes" run_backend_selection
expect_pass "malformed staged representation promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture helper-only
write_backend_class "$BACKEND_DIRECTORY/Orphan.java" "$BACKEND_PACKAGE" Orphan
expect_pass "helper without a changed exact pair is evaluated" run_backend_selection
expect_pass "helper-only change promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture public-test
write_backend_public_class "$BACKEND_DIRECTORY/PublicTest.java" "$BACKEND_PACKAGE" PublicTest
expect_pass "public changed test is evaluated" run_backend_selection
expect_pass "public changed test promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture filename-mismatch
write_backend_class "$BACKEND_DIRECTORY/ExpectedTest.java" "$BACKEND_PACKAGE" DifferentTest
expect_pass "filename and declaration mismatch is evaluated" run_backend_selection
expect_pass "filename mismatch promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture package-mismatch
write_backend_class "$BACKEND_DIRECTORY/PackageTest.java" com.pinpop.other PackageTest
expect_pass "path and package mismatch is evaluated" run_backend_selection
expect_pass "package mismatch promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture additional-top-level
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf 'package %s;\nclass MultipleTest {}\nclass Extra {}\n' "$BACKEND_PACKAGE" \
  >"$BACKEND_ROOT/$BACKEND_DIRECTORY/MultipleTest.java"
expect_pass "multiple top-level declarations are evaluated" run_backend_selection
expect_pass "additional top-level declaration promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture carriage-return-additional-top-level
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf 'package %s;\rclass CarriageAmbiguousTest {}\r// comment\rclass Hidden {}\r' \
  "$BACKEND_PACKAGE" >"$BACKEND_ROOT/$BACKEND_DIRECTORY/CarriageAmbiguousTest.java"
expect_pass "standalone carriage return exposes an additional top-level declaration" run_backend_selection
expect_pass "CR-only hidden declaration promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture wrong-kind
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf 'package %s;\ninterface InterfaceTest {}\n' "$BACKEND_PACKAGE" \
  >"$BACKEND_ROOT/$BACKEND_DIRECTORY/InterfaceTest.java"
expect_pass "non-class top-level declaration is evaluated" run_backend_selection
expect_pass "interface test promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture bodyless
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf 'package %s;\nclass BodylessTest;\n' "$BACKEND_PACKAGE" \
  >"$BACKEND_ROOT/$BACKEND_DIRECTORY/BodylessTest.java"
expect_pass "bodyless class declaration is evaluated" run_backend_selection
expect_pass "bodyless class promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture lexical-ambiguity
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf 'package %s;\nclass AmbiguousTest { /* unterminated\n' "$BACKEND_PACKAGE" \
  >"$BACKEND_ROOT/$BACKEND_DIRECTORY/AmbiguousTest.java"
expect_pass "unterminated lexical construct is evaluated" run_backend_selection
expect_pass "lexical ambiguity promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture unicode-escape
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
printf 'package %s;\nclass UnicodeTest { String value = "\\u0041"; }\n' "$BACKEND_PACKAGE" \
  >"$BACKEND_ROOT/$BACKEND_DIRECTORY/UnicodeTest.java"
expect_pass "Unicode escape ambiguity is evaluated" run_backend_selection
expect_pass "Unicode escape promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture deletion
write_backend_class "$BACKEND_DIRECTORY/DeletedTest.java" "$BACKEND_PACKAGE" DeletedTest
set_backend_base
rm "$BACKEND_ROOT/$BACKEND_DIRECTORY/DeletedTest.java"
expect_pass "deleted test path is evaluated" run_backend_selection
expect_pass "test deletion promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture rename
write_backend_class "$BACKEND_DIRECTORY/OldTest.java" "$BACKEND_PACKAGE" OldTest
set_backend_base
git -C "$BACKEND_ROOT" mv "$BACKEND_DIRECTORY/OldTest.java" "$BACKEND_DIRECTORY/NewTest.java"
write_backend_class "$BACKEND_DIRECTORY/NewTest.java" "$BACKEND_PACKAGE" NewTest
expect_pass "rename-off old and new paths are evaluated" run_backend_selection
expect_pass "test rename promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture nonregular
mkdir -p "$BACKEND_ROOT/$BACKEND_DIRECTORY"
ln -s README.md "$BACKEND_ROOT/$BACKEND_DIRECTORY/LinkedTest.java"
expect_pass "nonregular changed test is evaluated" run_backend_selection
expect_pass "nonregular changed test promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture selector-cap
for index in $(seq -w 1 33); do
  write_backend_class "$BACKEND_DIRECTORY/Cap${index}Test.java" "$BACKEND_PACKAGE" "Cap${index}Test"
done
expect_pass "more than 32 changed selectors are evaluated with a fixed cap" run_backend_selection
expect_pass "selector cap overflow promotes to aggregate" assert_backend_selection aggregate ""

prepare_backend_fixture auxiliary-cap
for index in $(seq -w 1 31); do
  write_backend_class "$BACKEND_DIRECTORY/Aux${index}Test.java" "$BACKEND_PACKAGE" "Aux${index}Test"
done
write_backend_class "$BACKEND_DIRECTORY/CapConsumerTest.java" "$BACKEND_PACKAGE" \
  CapConsumerTest '  SnapshotCapHelper helper;'
set_backend_base
write_backend_class "$BACKEND_DIRECTORY/SnapshotCapHelper.java" "$BACKEND_PACKAGE" SnapshotCapHelper
write_backend_class "$BACKEND_DIRECTORY/SnapshotCapHelperTest.java" "$BACKEND_PACKAGE" \
  SnapshotCapHelperTest '  SnapshotCapHelper helper;'
expect_pass "same-package auxiliary snapshot stops at the 33rd test" run_backend_selection
expect_pass "auxiliary snapshot cap overflow promotes to aggregate" assert_backend_selection aggregate ""
