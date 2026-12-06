#!/usr/bin/env bash

LIFECYCLE_VALIDATOR="$ROOT_DIR/scripts/harness/validate-pr-lifecycle.mjs"

write_lifecycle_spec() {
  local root="$1"
  local status="${2:-Approved}"
  local review_required="${3:-verifier+reviewer}"
  mkdir -p "$root/docs/specs/features/demo/work-items"
  printf '%s\n' \
    '# Spec: Demo' \
    "Status: $status" \
    'Approval: Approved' \
    'Approved by: spec-approver' \
    'Approved at: 2026-08-30T00:00:00Z' \
    'Approval reference: fixture-approval' \
    'Feature slug: `demo`' \
    'Surfaces: web' \
    'Implementation ref: TODO' \
    "Review required: $review_required" \
    'Review result: Pending' \
    'Reviewed by: TODO' \
    'Reviewed at: TODO' \
    '## Intent' \
    'Demo contract.' \
    'Status: contract body must remain unchanged.' \
    '## Domain Impact' \
    'Synthetic lifecycle domain impact.' \
    '## Domain Review' \
    'Assignments: historical reviewer' \
    'Result: Pass' \
    'Evidence: historical domain note' \
    '## Implementation Plan' \
    'Preserve the approved static snapshot.' \
    '## Acceptance Criteria' \
    '- [ ] AC1: Demo works.' \
    '## Notes' \
    '- [ ] AC1: noncontract checkbox-like body must remain unchanged.' \
    '```md' \
    '## Verification Results' \
    'Status: fenced body must remain unchanged.' \
    '```' \
    '## Verification Results' \
    'Result: Pending' \
    'Base ref: TODO' \
    '## Verification Review' \
    'Verdict: Pending' >"$root/docs/specs/features/demo/spec.md"
}

write_lifecycle_work() {
  local root="$1"
  local status="$2"
  local approved_ref="${3:-TODO}"
  local verification_base="${4:-TODO}"
  local review_result="${5:-Pending}"
  local reviewed_by="${6:-TODO}"
  local reviewed_at="${7:-TODO}"
  local verification_result="Pending"
  local verified_by="TODO"
  local verified_at="TODO"
  local verification_body="Result: Pending

- Command: TODO
  - Result: Pending"
  local review_body="Result: Pending

- Finding: Pending"
  if [ "$status" = "Implemented" ]; then
    verification_result="Pass"
    verified_by="fixture-verifier"
    verified_at="2026-08-30T00:10:00Z"
    verification_body="Result: Pass

- Command: fixture scoped verification
  - Result: Pass"
  fi
  if [ "$review_result" = "Pass" ]; then
    review_body="Result: Pass

- Finding: No blocking finding"
  elif [ "$review_result" = "N/A" ]; then
    review_body="Result: N/A

- Finding: N/A"
  fi
  printf '%s\n' \
    '# Work Item: Demo work' \
    "Status: $status" \
    'Feature slug: `demo`' \
    'Work ID: `web-work`' \
    "Approved spec ref: $approved_ref" \
    'Surfaces: web' \
    "Path scope: ${LIFECYCLE_PATH_SCOPE:-frontend/apps/web/src/}" \
    'Acceptance criteria: AC1' \
    'Depends on: N/A' \
    'Owner: fixture-owner' \
    'Merged ref: TODO' \
    "Verification base ref: $verification_base" \
    "Verification result: $verification_result" \
    "Verified by: $verified_by" \
    "Verified at: $verified_at" \
    "Review result: $review_result" \
    "Reviewed by: $reviewed_by" \
    "Reviewed at: $reviewed_at" \
    '## Scope' \
    'Implement the Web fixture.' \
    'Review result: work scope body must remain unchanged.' \
    '## Merge Safety' \
    'Keep the spec unchanged.' \
    '## Verification Plan' \
    'Run the fixture validator.' \
    '## Verification Results' \
    "$verification_body" \
    '## Review Results' \
    "$review_body" >"$root/docs/specs/features/demo/work-items/web-work.md"
}

prepare_lifecycle_fixture() {
  local name="$1"
  local review_required="${2:-verifier+reviewer}"
  LIFECYCLE_PATH_SCOPE=frontend/apps/web/src/
  LIFECYCLE_ROOT="$TMP_DIR/lifecycle-$name"
  init_repo "$LIFECYCLE_ROOT"
  mkdir -p "$LIFECYCLE_ROOT/scripts/harness"
  cp "$ROOT_DIR/scripts/harness/legacy-compatibility.mjs" "$LIFECYCLE_ROOT/scripts/harness/"
  printf '%s\n' '# fixture' >"$LIFECYCLE_ROOT/README.md"
  commit_all "$LIFECYCLE_ROOT" "initial fixture"
  write_lifecycle_spec "$LIFECYCLE_ROOT" Approved "$review_required"
  write_lifecycle_work "$LIFECYCLE_ROOT" Planned
  commit_all "$LIFECYCLE_ROOT" "approve demo"
  LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
  LIFECYCLE_APPROVED_REF="$LIFECYCLE_BASE"
  LIFECYCLE_WORK="docs/specs/features/demo/work-items/web-work.md"
  LIFECYCLE_SOURCE="frontend/apps/web/src/feature.ts"
  mkdir -p "$LIFECYCLE_ROOT/frontend/apps/web/src"
  LIFECYCLE_EMPTY="$TMP_DIR/lifecycle-$name-empty.nul"
  write_nul "$LIFECYCLE_EMPTY"
}

run_local_lifecycle_validator() {
  PINPOP_PR_BASE_BRANCH='' \
  PINPOP_PUSH_BRANCH='' \
  PINPOP_REF_CREATED=false \
    node "$LIFECYCLE_VALIDATOR" "$@"
}

run_lifecycle_paths() {
  local paths_file="$1"
  local surfaces_file="$2"
  (
    cd "$LIFECYCLE_ROOT"
    PINPOP_ROOT_DIR="$LIFECYCLE_ROOT" \
    PINPOP_STAGED_DATASET="$LIFECYCLE_EMPTY" \
    PINPOP_UNSTAGED_DATASET="$LIFECYCLE_EMPTY" \
    PINPOP_UNTRACKED_DATASET="$LIFECYCLE_EMPTY" \
      run_local_lifecycle_validator "$LIFECYCLE_BASE" "$paths_file" "$surfaces_file" established
  )
}

mutate_lifecycle_domain_review() {
  node - "$1/docs/specs/features/demo/spec.md" "$2" <<'JS'
const fs = require('fs');
const [file, mutation] = process.argv.slice(2);
const source = fs.readFileSync(file, 'utf8');
const pattern = /^## Domain Review\n[\s\S]*?(?=^## )/m;
if (!pattern.test(source)) throw new Error('missing old Domain Review fixture');
fs.writeFileSync(file, source.replace(pattern, block => mutation === 'delete' ? '' : block.replace('historical domain note', 'changed domain note')));
JS
}

prepare_work_candidate() {
  local name="$1"
  local review_required="${2:-verifier+reviewer}"
  prepare_lifecycle_fixture "$name" "$review_required"
  printf '%s\n' 'export const demo = true;' >"$LIFECYCLE_ROOT/$LIFECYCLE_SOURCE"
  LIFECYCLE_PATHS="$TMP_DIR/lifecycle-$name-paths.nul"
  LIFECYCLE_SURFACES="$TMP_DIR/lifecycle-$name-surfaces"
  write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_SOURCE"
  printf '%s\n' web >"$LIFECYCLE_SURFACES"
}

prepare_nonsmall_work_candidate() {
  prepare_work_candidate "$1"
  rm "$LIFECYCLE_ROOT/$LIFECYCLE_SOURCE"
  LIFECYCLE_PATH_SCOPE=frontend/apps/web/
  write_lifecycle_work "$LIFECYCLE_ROOT" Planned
  git -C "$LIFECYCLE_ROOT" add "$LIFECYCLE_WORK"
  git -C "$LIFECYCLE_ROOT" commit --amend --no-edit -q
  LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
  LIFECYCLE_APPROVED_REF="$LIFECYCLE_BASE"
  LIFECYCLE_SOURCE=frontend/apps/web/next.config.ts
  printf 'export const configuration = true;\n' >"$LIFECYCLE_ROOT/$LIFECYCLE_SOURCE"
  write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_SOURCE"
}

write_pre_v2_mixed_cohort() {
  local root="$1"
  PRE_V2_IMPLEMENTED_PATH="docs/specs/features/pre-v2-implemented/work-items/legacy-work.md"
  PRE_V2_PLANNED_PATH="docs/specs/features/pre-v2-planned/work-items/next-work.md"
  mkdir -p "$root/docs/specs/features/pre-v2-implemented/work-items" \
    "$root/docs/specs/features/pre-v2-planned/work-items"
  printf '%s\n' \
    '# Spec: Pre-v2 implemented cohort' \
    'Status: Approved' \
    'Feature slug: `pre-v2-implemented`' \
    'Surfaces: repository' \
    >"$root/docs/specs/features/pre-v2-implemented/spec.md"
  printf '%s\n' \
    '# Work Item: Legacy implemented work' \
    'Status: Implemented' \
    'Feature slug: `pre-v2-implemented`' \
    'Work ID: `legacy-work`' \
    'Path scope: docs/legacy-implemented/' \
    'Verification base ref: pre-v2-legacy-v' \
    'Verification result: Pass' \
    '## Verification Plan' \
    '- Freshness mode: canonical-v1' \
    >"$root/$PRE_V2_IMPLEMENTED_PATH"
  printf '%s\n' \
    '# Spec: Pre-v2 planned cohort' \
    'Status: Approved' \
    'Feature slug: `pre-v2-planned`' \
    'Surfaces: repository' \
    >"$root/docs/specs/features/pre-v2-planned/spec.md"
  printf '%s\n' \
    '# Work Item: Legacy planned work' \
    'Status: Planned' \
    'Feature slug: `pre-v2-planned`' \
    'Work ID: `next-work`' \
    'Path scope: docs/legacy-planned/' \
    'Verification result: Pending' \
    '## Verification Plan' \
    '- Freshness mode: canonical-v1' \
    >"$root/$PRE_V2_PLANNED_PATH"
}

assert_pre_v2_cohort_unchanged() {
  local root="$1" base_ref="$2"
  [ "$(git -C "$root" hash-object "$PRE_V2_IMPLEMENTED_PATH")" \
      = "$(git -C "$root" rev-parse "$base_ref:$PRE_V2_IMPLEMENTED_PATH")" ] \
    && [ "$(git -C "$root" hash-object "$PRE_V2_PLANNED_PATH")" \
      = "$(git -C "$root" rev-parse "$base_ref:$PRE_V2_PLANNED_PATH")" ]
}

inject_legacy_work_record() {
  local root="$1" path="$2"
  node - "$root/$path" <<'JS'
const fs = require('fs');
const path = process.argv[2];
const source = fs.readFileSync(path, 'utf8');
const before = '## Verification Plan\nRun the fixture validator.\n## Verification Results';
const after = '## Verification Plan\nRun the fixture validator.\n- Freshness mode: historical compatibility\n## Verification Digest\nPath: historical\nEntry: unchanged\n## Verification Results';
if (!source.includes(before)) process.exit(1);
fs.writeFileSync(path, source.replace(before, after));
JS
}

assert_lifecycle_phase() {
  local expected="$1" output
  shift
  output="$("$@")" || return $?
  printf '%s\n' "$output"
  grep -Fxq "phase=$expected" <<<"$output"
}

prepare_small_frontend_fixture() {
  LIFECYCLE_ROOT="$TMP_DIR/small-$1"
  init_repo "$LIFECYCLE_ROOT"
  mkdir -p "$LIFECYCLE_ROOT/docs/specs/features" "$LIFECYCLE_ROOT/frontend/apps/web/src"
  printf 'fixture\n' >"$LIFECYCLE_ROOT/README.md"
  commit_all "$LIFECYCLE_ROOT" "small baseline without Work"
  LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
  LIFECYCLE_EMPTY="$TMP_DIR/small-$1-empty.nul"
  LIFECYCLE_PATHS="$TMP_DIR/small-$1-paths.nul"
  LIFECYCLE_SURFACES="$TMP_DIR/small-$1-surfaces"
  write_nul "$LIFECYCLE_EMPTY"
  : >"$LIFECYCLE_SURFACES"
}

small_path_case() {
  local path="$1"
  prepare_small_frontend_fixture "path-$passed"
  mkdir -p "$LIFECYCLE_ROOT/$(dirname "$path")"
  printf 'fixture\n' >"$LIFECYCLE_ROOT/$path"
  write_nul "$LIFECYCLE_PATHS" "$path"
  assert_lifecycle_phase small run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
}

for path in frontend/apps/web/src/ui.tsx frontend/apps/web/public/icon.svg frontend/apps/web/e2e/navigation.test.ts \
  frontend/apps/native/src/screen.tsx frontend/apps/native/assets/icon.png frontend/apps/native/App.tsx \
  frontend/apps/native/global.css frontend/packages/shared/src/variant.ts frontend/packages/design-system/src/tokens.ts \
  frontend/packages/design-system/test/tokens.test.ts; do
  expect_pass "small admits source without a Work: $path" small_path_case "$path"
done
for path in frontend/apps/web/next.config.ts frontend/apps/native/index.ts frontend/apps/native/app.config.ts \
  package.json pnpm-lock.yaml scripts/ui-helper.mjs \
  frontend/apps/native/metro.config.js frontend/apps/web/tsconfig.json frontend/apps/web/playwright.config.ts \
  frontend/packages/shared/package.json frontend/packages/shared/src/nested/package.json \
  frontend/apps/web/src/nested/pnpm-lock.yaml frontend/apps/web/src/infra/state.ts \
  frontend/apps/web/src/scripts/deploy-ui/apply.sh frontend/packages/shared/scripts/build.mjs \
  frontend/packages/shared/data/theme.json frontend/packages/unknown/src/ui.ts backend/src/UI.java \
  .github/workflows/check.yml docs/harness/unknown.md; do
  expect_fail "small excludes non-UI boundary: $path" "exactly one Planned work item" small_path_case "$path"
done

# Branding exceptions use synthetic existing files, never product source/history.
prepare_branding_fixture() {
  prepare_small_frontend_fixture "branding-$1"
  node - "$LIFECYCLE_ROOT" "$1" <<'JS'
const fs = require('node:fs'), p = require('node:path'), root = process.argv[2];
const native = 'frontend/apps/native/';
const write = (file, text) => { fs.mkdirSync(p.dirname(p.join(root,file)), {recursive:true}); fs.writeFileSync(p.join(root,file),text); };
const adaptive = { foregroundImage:'./assets/before.png', backgroundImage:'./assets/before.png', backgroundColor:'#FFFFFF' };
if (process.argv[3] === 'background-add') delete adaptive.backgroundImage;
write(native+'app.json', JSON.stringify({expo:{name:'Before',slug:'stable',icon:'./assets/before.png',version:'1.0.0',ios:{bundleIdentifier:'test.stable'},android:{adaptiveIcon:adaptive,permissions:[]},web:{favicon:'./assets/before.png'}}}));
write(native+'plugins/withPinPopShareIngestion.cjs', 'const xml = `<key>CFBundleDisplayName</key><string>Before</string>`;\nfunction host(mod) {\n  mod.modResults.CFBundleDisplayName = \'Before\';\n  return mod;\n}\n');
if (process.argv[3] === 'sentinel-collision') fs.appendFileSync(p.join(root,native+'plugins/withPinPopShareIngestion.cjs'), '// <key>CFBundleDisplayName</key><string><branding-name></string>\n');
write(native+'ios-share-extension/ShareViewController.swift', 'switch status {\ncase .rejected:\n  message.text = "Before 앱에서 로그인과 공유 설정을 확인한 후 다시 공유해 주세요."\n}\n');
write(native+'assets/before.png','synthetic-image-before');
write(native+'assets/after.png','synthetic-image-after');
JS
  commit_all "$LIFECYCLE_ROOT" 'existing branding baseline'
  LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
}

mutate_branding_fixture() {
  node - "$LIFECYCLE_ROOT" "$1" <<'JS'
const fs=require('node:fs'), p=require('node:path'), root=process.argv[2], kind=process.argv[3];
const native='frontend/apps/native/', config=native+'app.json', plugin=native+'plugins/withPinPopShareIngestion.cjs', swift=native+'ios-share-extension/ShareViewController.swift';
const read=f=>fs.readFileSync(p.join(root,f),'utf8');
const write=(f,s)=>fs.writeFileSync(p.join(root,f),s);
let paths=[config];
const json=fn=>{const x=JSON.parse(read(config));fn(x.expo);write(config,JSON.stringify(x));};
const label='도토링크 2.0';
if(kind==='name') json(x=>x.name=label);
else if(kind==='icon') json(x=>x.icon='./assets/after.png');
else if(kind==='foreground') json(x=>x.android.adaptiveIcon.foregroundImage='./assets/after.png');
else if(kind==='background') json(x=>x.android.adaptiveIcon.backgroundImage='./assets/after.png');
else if(kind==='background-remove') json(x=>delete x.android.adaptiveIcon.backgroundImage);
else if(kind==='background-add') json(x=>x.android.adaptiveIcon.backgroundImage='./assets/after.png');
else if(kind==='favicon') json(x=>x.web.favicon='./assets/after.png');
else if(kind==='xml') {paths=[plugin];write(plugin,read(plugin).replace('<string>Before</string>',`<string>${label}</string>`));}
else if(kind==='host') {paths=[plugin];write(plugin,read(plugin).replace("= 'Before'",`= '${label}'`));}
else if(kind==='swift') {paths=[swift];write(swift,read(swift).replace('Before 앱에서',`${label} 앱에서`));}
else if(kind==='all') {paths=[config,plugin,swift,native+'src/view.ts'];json(x=>{x.name=label;x.icon='./assets/after.png';delete x.android.adaptiveIcon.backgroundImage;});write(plugin,read(plugin).replaceAll('Before',label));write(swift,read(swift).replace('Before',label));fs.mkdirSync(p.join(root,native+'src'),{recursive:true});write(native+'src/view.ts','export const display = true;\n');}
else if(kind==='new-asset') {paths=[config,native+'assets/new.png'];write(native+'assets/new.png','new untracked image');json(x=>x.icon='./assets/new.png');}
else if(kind==='slug') json(x=>x.slug='changed');
else if(kind==='version') json(x=>x.version='2.0.0');
else if(kind==='bundle') json(x=>x.ios.bundleIdentifier='changed.identity');
else if(kind==='permissions') json(x=>x.android.permissions=['new.permission']);
else if(kind==='scheme') json(x=>x.scheme='changed');
else if(kind==='api') json(x=>x.extra={apiOrigin:'https://example.invalid'});
else if(kind==='color') json(x=>x.android.adaptiveIcon.backgroundColor='#000000');
else if(kind==='type') json(x=>x.name=3);
else if(kind==='blank') json(x=>x.name=' ');
else if(kind==='long') json(x=>x.name='x'.repeat(65));
else if(kind==='trim') json(x=>x.name=' After');
else if(kind==='foreground-delete') json(x=>delete x.android.adaptiveIcon.foregroundImage);
else if(kind==='parent-array') json(x=>x.android.adaptiveIcon=[]);
else if(kind==='duplicate') write(config,read(config).replace('"name":"Before"','"name":"Hidden","name":"Before"'));
else if(kind==='escaped-duplicate') write(config,read(config).replace('"name":"Before"','"na\\u006de":"Hidden","name":"Before"'));
else if(kind==='nested-duplicate') write(config,read(config).replace('"bundleIdentifier":"test.stable"','"bundleIdentifier":"hidden","bundleIdentifier":"test.stable"'));
else if(kind==='malformed') write(config,'{"expo":');
else if(kind==='utf8') fs.writeFileSync(p.join(root,config),Buffer.concat([Buffer.from(read(config)),Buffer.from([255])]));
else if(kind==='url') json(x=>x.icon='https://example.invalid/icon.png');
else if(kind==='absolute') json(x=>x.icon='/assets/before.png');
else if(kind==='traversal') json(x=>x.icon='./assets/../assets/before.png');
else if(kind==='empty-segment') json(x=>x.icon='./assets//before.png');
else if(kind==='encoded') json(x=>x.icon='./assets/%62efore.png');
else if(kind==='wildcard') json(x=>x.icon='./assets/*.png');
else if(kind==='query') json(x=>x.icon='./assets/before.png?q=.png');
else if(kind==='backslash') json(x=>x.icon='./assets/\\before.png');
else if(kind==='control-icon') {const file='assets/control\u0085.png';paths=[config,native+file];write(native+file,'regular control-named image');json(x=>x.icon='./'+file);}
else if(kind==='missing-icon') json(x=>x.icon='./assets/missing.png');
else if(kind==='icon-symlink') {paths=[config,native+'assets/link.png'];fs.symlinkSync('before.png',p.join(root,native+'assets/link.png'));json(x=>x.icon='./assets/link.png');}
else if(kind==='icon-ancestor-symlink') {paths=[config,native+'assets/linked'];fs.symlinkSync('.',p.join(root,native+'assets/linked'));json(x=>x.icon='./assets/linked/before.png');}
else if(kind==='sentinel-collision') {paths=[plugin];write(plugin,read(plugin).replace('<string>Before</string>','<string><branding-name></string>').replace('// <key>CFBundleDisplayName</key><string><branding-name></string>','// <key>CFBundleDisplayName</key><string>After</string>'));}
else if(kind==='plugin-code') {paths=[plugin];write(plugin,read(plugin).replace('return mod;','return malicious(mod);'));}
else if(kind==='plugin-slot-missing') {paths=[plugin];write(plugin,read(plugin).replace('mod.modResults.CFBundleDisplayName','mod.modResults.name'));}
else if(kind==='plugin-slot-duplicate') {paths=[plugin];write(plugin,read(plugin)+"  mod.modResults.CFBundleDisplayName = 'After';\n");}
else if(kind==='template-injection') {paths=[plugin];write(plugin,read(plugin).replace('<string>Before</string>','<string>${run()}</string>'));}
else if(kind==='xml-injection') {paths=[plugin];write(plugin,read(plugin).replace('<string>Before</string>','<string>After</string><key>Injected</key><string>yes</string>'));}
else if(kind==='backtick') {paths=[plugin];write(plugin,read(plugin).replace('<string>Before</string>','<string>`run()`</string>'));}
else if(kind==='quote-escape') {paths=[plugin];write(plugin,read(plugin).replace("'Before'","'After\\\';run();//'"));}
else if(kind==='swift-code') {paths=[swift];write(swift,read(swift).replace('switch status','switch unsafeStatus'));}
else if(kind==='swift-injection') {paths=[swift];write(swift,read(swift).replace('Before 앱에서','\\(run()) 앱에서'));}
else if(kind==='swift-suffix') {paths=[swift];write(swift,read(swift).replace('로그인과 공유 설정','다른 설정'));}
else if(kind==='plugin-other-file') {paths=[native+'plugins/other.cjs'];write(paths[0],read(plugin).replaceAll('Before','After'));}
else if(kind==='swift-other-file') {paths=[native+'ios-share-extension/Other.swift'];write(paths[0],read(swift).replace('Before','After'));}
else if(kind==='mode') fs.chmodSync(p.join(root,config),0o755);
else if(kind==='delete') fs.unlinkSync(p.join(root,config));
else if(kind==='rename') {paths=[config,native+'src/app.json'];fs.mkdirSync(p.join(root,native+'src'),{recursive:true});fs.renameSync(p.join(root,config),p.join(root,native+'src/app.json'));}
else if(kind==='config-symlink') {fs.renameSync(p.join(root,config),p.join(root,'config.json'));fs.symlinkSync('../../../config.json',p.join(root,config));}
else throw Error('unknown branding case '+kind);
fs.writeFileSync(p.join(root,'..','branding-paths.nul'),paths.sort().join('\0')+'\0');
JS
  cp "$LIFECYCLE_ROOT/../branding-paths.nul" "$LIFECYCLE_PATHS"
}
branding_case() {
  prepare_branding_fixture "$1"
  mutate_branding_fixture "$1"
  assert_lifecycle_phase small run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
}
for kind in name icon foreground background background-remove background-add favicon xml host swift all new-asset; do
  expect_pass "small branding admits $kind without changing app checks" branding_case "$kind"
done
for kind in slug version bundle permissions scheme api color type blank long trim foreground-delete parent-array \
  duplicate escaped-duplicate nested-duplicate malformed utf8 url absolute traversal empty-segment encoded wildcard query backslash control-icon missing-icon \
  icon-symlink icon-ancestor-symlink sentinel-collision plugin-code plugin-slot-missing plugin-slot-duplicate template-injection xml-injection backtick quote-escape \
  swift-code swift-injection swift-suffix plugin-other-file swift-other-file mode delete rename config-symlink; do
  expect_fail "small branding rejects $kind" 'exactly one Planned work item' branding_case "$kind"
done

prepare_branding_fixture staged-asset
mutate_branding_fixture new-asset
git -C "$LIFECYCLE_ROOT" add frontend/apps/native/app.json
expect_fail 'staged branding cannot depend on a worktree-only icon' 'exactly one Planned work item' \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
git -C "$LIFECYCLE_ROOT" add frontend/apps/native/assets/new.png
expect_pass 'staged branding with its staged new asset is small' \
  assert_lifecycle_phase small run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

for snapshot in index HEAD; do
  prepare_branding_fixture "hidden-$snapshot"
  mutate_branding_fixture permissions
  git -C "$LIFECYCLE_ROOT" add frontend/apps/native/app.json
  if [ "$snapshot" = HEAD ]; then git -C "$LIFECYCLE_ROOT" commit -qm 'intermediate forbidden permission'; fi
  git -C "$LIFECYCLE_ROOT" show "$LIFECYCLE_BASE:frontend/apps/native/app.json" >"$LIFECYCLE_ROOT/frontend/apps/native/app.json"
  expect_fail "current branding cannot hide forbidden $snapshot bytes" 'exactly one Planned work item' \
    run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
done

prepare_branding_fixture added-config
git -C "$LIFECYCLE_ROOT" rm -q frontend/apps/native/app.json
commit_all "$LIFECYCLE_ROOT" 'no baseline app config'
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
git -C "$LIFECYCLE_ROOT" show HEAD^:frontend/apps/native/app.json >"$LIFECYCLE_ROOT/frontend/apps/native/app.json"
write_nul "$LIFECYCLE_PATHS" frontend/apps/native/app.json
expect_fail 'new app config cannot enter a presentation exception' 'exactly one Planned work item' \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_branding_fixture artifact-mixed
mutate_branding_fixture name
mkdir -p "$LIFECYCLE_ROOT/docs/specs/features/demo"
printf 'review\n' >"$LIFECYCLE_ROOT/docs/specs/features/demo/review.md"
write_nul "$LIFECYCLE_PATHS" docs/specs/features/demo/review.md frontend/apps/native/app.json
expect_fail 'branding exception cannot bypass explicit lifecycle artifacts' 'review.md can change only in a closure PR' \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_branding_fixture broad-work
write_lifecycle_spec "$LIFECYCLE_ROOT"
write_lifecycle_work "$LIFECYCLE_ROOT" Planned
sed -i.bak 's@Path scope: .*@Path scope: frontend/@' "$LIFECYCLE_ROOT/docs/specs/features/demo/work-items/web-work.md"
rm "$LIFECYCLE_ROOT/docs/specs/features/demo/work-items/web-work.md.bak"
cp "$LIFECYCLE_ROOT/docs/specs/features/demo/work-items/web-work.md" "$LIFECYCLE_ROOT/docs/specs/features/demo/work-items/overlap.md"
commit_all "$LIFECYCLE_ROOT" 'broad overlapping Planned Work baseline'
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
mutate_branding_fixture name
expect_pass 'independent branding is not captured by overlapping Planned Work' \
  assert_lifecycle_phase small run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_small_frontend_fixture docs-mixed
for path in frontend/apps/web/src/ui.tsx README.md LICENSE LICENSE.font CHANGELOG.md docs/architecture/proposals/ui.md; do
  mkdir -p "$LIFECYCLE_ROOT/$(dirname "$path")"
  printf 'updated\n' >"$LIFECYCLE_ROOT/$path"
done
write_nul "$LIFECYCLE_PATHS" CHANGELOG.md LICENSE LICENSE.font README.md docs/architecture/proposals/ui.md frontend/apps/web/src/ui.tsx
expect_pass "small frontend permits existing noncontract documentation" \
  assert_lifecycle_phase small run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_small_frontend_fixture moves
printf 'before\n' >"$LIFECYCLE_ROOT/frontend/apps/web/src/before.ts"
commit_all "$LIFECYCLE_ROOT" "original UI"
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
mv "$LIFECYCLE_ROOT/frontend/apps/web/src/before.ts" "$LIFECYCLE_ROOT/frontend/apps/web/src/after.ts"
write_nul "$LIFECYCLE_PATHS" frontend/apps/web/src/after.ts frontend/apps/web/src/before.ts
expect_pass "small checks allowed old and new paths of a move" \
  assert_lifecycle_phase small run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
prepare_small_frontend_fixture forbidden-move
printf 'configuration\n' >"$LIFECYCLE_ROOT/frontend/apps/web/next.config.ts"
commit_all "$LIFECYCLE_ROOT" "original configuration"
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
mv "$LIFECYCLE_ROOT/frontend/apps/web/next.config.ts" "$LIFECYCLE_ROOT/frontend/apps/web/src/after.ts"
write_nul "$LIFECYCLE_PATHS" frontend/apps/web/next.config.ts frontend/apps/web/src/after.ts
expect_fail "an old non-small path cannot be hidden by moving into src" "exactly one Planned work item" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
write_nul "$LIFECYCLE_PATHS" frontend/apps/web/src/missing.ts
expect_fail "small rejects a path absent from every snapshot" "absent from every snapshot" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_small_frontend_fixture representation
SMALL_SOURCE=frontend/apps/web/src/ui.ts
ln -s ../../../README.md "$LIFECYCLE_ROOT/$SMALL_SOURCE"
write_nul "$LIFECYCLE_PATHS" "$SMALL_SOURCE"
expect_fail "small rejects a symlink even at an allowed path" "exactly one Planned work item" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
git -C "$LIFECYCLE_ROOT" add "$SMALL_SOURCE"
rm "$LIFECYCLE_ROOT/$SMALL_SOURCE"
printf 'regular worktree\n' >"$LIFECYCLE_ROOT/$SMALL_SOURCE"
expect_fail "regular worktree cannot hide a staged symlink" "exactly one Planned work item" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
git -C "$LIFECYCLE_ROOT" commit -qm "symlink snapshot"
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
git -C "$LIFECYCLE_ROOT" add "$SMALL_SOURCE"
expect_fail "small rejects a nonregular base despite regular current representations" "exactly one Planned work item" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_small_frontend_fixture review-mixed
printf 'UI\n' >"$LIFECYCLE_ROOT/frontend/apps/web/src/ui.ts"
mkdir -p "$LIFECYCLE_ROOT/docs/specs/features/demo"
printf 'review\n' >"$LIFECYCLE_ROOT/docs/specs/features/demo/review.md"
write_nul "$LIFECYCLE_PATHS" docs/specs/features/demo/review.md frontend/apps/web/src/ui.ts
expect_fail "review plus UI cannot take small admission" "review.md can change only in a closure PR" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_work_candidate candidate
expect_pass "independent small is not owned by an overlapping Planned Work" \
  assert_lifecycle_phase small run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
cp "$LIFECYCLE_ROOT/$LIFECYCLE_WORK" "$LIFECYCLE_ROOT/docs/specs/features/demo/work-items/overlap.md"
expect_pass "multiple broad Work scopes do not lock independent small" \
  assert_lifecycle_phase small run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
write_lifecycle_spec "$LIFECYCLE_ROOT" Reviewed
git -C "$LIFECYCLE_ROOT" add docs/specs/features/demo
git -C "$LIFECYCLE_ROOT" commit -qm "historical reviewed UI"
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
expect_pass "Reviewed UI details can be maintained without rewriting artifacts" \
  assert_lifecycle_phase small run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_work_candidate pre-v2-mixed-cohort
git -C "$LIFECYCLE_ROOT" stash push -qu -m pre-v2-mixed-source
write_pre_v2_mixed_cohort "$LIFECYCLE_ROOT"
commit_all "$LIFECYCLE_ROOT" "add mixed pre-v2 active cohort"
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
git -C "$LIFECYCLE_ROOT" stash pop -q
expect_pass "small frontend does not reset base-Implemented or rewrite base-Planned evidence" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
expect_pass "mixed pre-v2 cohort bytes remain unchanged during v2 work" \
  assert_pre_v2_cohort_unchanged "$LIFECYCLE_ROOT" "$LIFECYCLE_BASE"

prepare_lifecycle_fixture full-control-pre-v2-mixed-cohort
sed -i.bak \
  -e 's/Surfaces: web/Surfaces: repository/' \
  "$LIFECYCLE_ROOT/docs/specs/features/demo/spec.md"
rm "$LIFECYCLE_ROOT/docs/specs/features/demo/spec.md.bak"
sed -i.bak \
  -e 's/Surfaces: web/Surfaces: repository/' \
  -e 's#Path scope: frontend/apps/web/src/#Path scope: scripts/harness/#' \
  "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK.bak"
git -C "$LIFECYCLE_ROOT" add \
  docs/specs/features/demo/spec.md "$LIFECYCLE_WORK"
git -C "$LIFECYCLE_ROOT" commit --amend --no-edit -q
write_pre_v2_mixed_cohort "$LIFECYCLE_ROOT"
commit_all "$LIFECYCLE_ROOT" "approve repository-control work beside mixed pre-v2 cohort"
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
LIFECYCLE_APPROVED_REF="$LIFECYCLE_BASE"
CONTROL_SOURCE="scripts/harness/runtime-control.mjs"
printf '%s\n' 'export const runtimeControl = true;' >"$LIFECYCLE_ROOT/$CONTROL_SOURCE"
CONTROL_PATHS="$TMP_DIR/lifecycle-full-control-pre-v2-paths.nul"
CONTROL_SURFACES="$TMP_DIR/lifecycle-full-control-pre-v2-surfaces"
CONTROL_PROFILES="$TMP_DIR/lifecycle-full-control-pre-v2-profiles"
CONTROL_MODE="$TMP_DIR/lifecycle-full-control-pre-v2-mode"
CONTROL_BREADTH="$TMP_DIR/lifecycle-full-control-pre-v2-breadth"
write_nul "$CONTROL_PATHS" "$CONTROL_SOURCE"
bash "$ROOT_DIR/scripts/harness/classify-changes.sh" \
  "$CONTROL_PATHS" "$CONTROL_SURFACES" "$CONTROL_PROFILES" "$CONTROL_MODE" "$CONTROL_BREADTH"
run_full_control_mixed_cohort() {
  [ "$(tr -d '\n' <"$CONTROL_MODE")" = full ] || return 1
  [ "$(tr -d '\n' <"$CONTROL_BREADTH")" = none ] || return 1
  [ "$(<"$CONTROL_SURFACES")" = repository ] || return 1
  (
    cd "$LIFECYCLE_ROOT"
    PINPOP_ROOT_DIR="$LIFECYCLE_ROOT" \
    PINPOP_STAGED_DATASET="$LIFECYCLE_EMPTY" \
    PINPOP_UNSTAGED_DATASET="$LIFECYCLE_EMPTY" \
    PINPOP_UNTRACKED_DATASET="$CONTROL_PATHS" \
      run_local_lifecycle_validator "$LIFECYCLE_BASE" \
        "$CONTROL_PATHS" "$CONTROL_SURFACES" established
  )
}
expect_pass "full-routed harness control work leaves unrelated pre-v2 evidence untouched" \
  run_full_control_mixed_cohort
run_full_control_with_ambient_develop_push() {
  (
    export PINPOP_PR_BASE_BRANCH=''
    export PINPOP_PUSH_BRANCH=develop
    export PINPOP_REF_CREATED=false
    assert_lifecycle_phase work-candidate run_full_control_mixed_cohort
  )
}
expect_pass "ambient develop push does not leak into a full-routed local Work fixture" \
  run_full_control_with_ambient_develop_push
expect_pass "full-routed harness control candidate preserves mixed pre-v2 cohort bytes" \
  assert_pre_v2_cohort_unchanged "$LIFECYCLE_ROOT" "$LIFECYCLE_BASE"

prepare_work_candidate base-legacy-planned-transition
git -C "$LIFECYCLE_ROOT" stash push -qu -m base-legacy-source
inject_legacy_work_record "$LIFECYCLE_ROOT" "$LIFECYCLE_WORK"
git -C "$LIFECYCLE_ROOT" add "$LIFECYCLE_WORK"
git -C "$LIFECYCLE_ROOT" commit --amend --no-edit -q
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
LIFECYCLE_APPROVED_REF="$LIFECYCLE_BASE"
git -C "$LIFECYCLE_ROOT" stash pop -q
commit_all "$LIFECYCLE_ROOT" "implement source for legacy Planned work"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE"
inject_legacy_work_record "$LIFECYCLE_ROOT" "$LIFECYCLE_WORK"
commit_all "$LIFECYCLE_ROOT" "record v2 evidence around unchanged legacy metadata"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_pass "base-existing legacy metadata survives an actual Planned to Implemented transition" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_lifecycle_fixture out-of-scope
printf '%s\n' outside >"$LIFECYCLE_ROOT/backend.txt"
write_nul "$TMP_DIR/lifecycle-out-of-scope-paths.nul" backend.txt "$LIFECYCLE_WORK"
printf '%s\n' backend >"$TMP_DIR/lifecycle-out-of-scope-surfaces"
expect_fail "source outside Approved Path scope fails" "outside declared Path scope" \
  run_lifecycle_paths "$TMP_DIR/lifecycle-out-of-scope-paths.nul" "$TMP_DIR/lifecycle-out-of-scope-surfaces"

prepare_lifecycle_fixture staged-artifact-shadow
sed -i.bak 's#Path scope: frontend/apps/web/src/#Path scope: backend/#' "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK.bak"
git -C "$LIFECYCLE_ROOT" add "$LIFECYCLE_WORK"
git -C "$LIFECYCLE_ROOT" show "HEAD:$LIFECYCLE_WORK" >"$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
write_nul "$TMP_DIR/lifecycle-staged-artifact-paths.nul" "$LIFECYCLE_WORK"
write_nul "$TMP_DIR/lifecycle-staged-artifact-staged.nul" "$LIFECYCLE_WORK"
: >"$TMP_DIR/lifecycle-staged-artifact-surfaces"
run_staged_artifact_shadow() {
  (
    cd "$LIFECYCLE_ROOT"
    PINPOP_ROOT_DIR="$LIFECYCLE_ROOT" \
    PINPOP_STAGED_DATASET="$TMP_DIR/lifecycle-staged-artifact-staged.nul" \
    PINPOP_UNSTAGED_DATASET="$LIFECYCLE_EMPTY" \
    PINPOP_UNTRACKED_DATASET="$LIFECYCLE_EMPTY" \
      run_local_lifecycle_validator "$LIFECYCLE_BASE" \
        "$TMP_DIR/lifecycle-staged-artifact-paths.nul" \
        "$TMP_DIR/lifecycle-staged-artifact-surfaces" established
  )
}
expect_fail "staged lifecycle artifact cannot be hidden by base-looking worktree bytes" \
  "staged lifecycle artifact must equal its worktree snapshot" run_staged_artifact_shadow

prepare_lifecycle_fixture committed-artifact-shadow
sed -i.bak 's#Path scope: frontend/apps/web/src/#Path scope: backend/#' "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK.bak"
commit_all "$LIFECYCLE_ROOT" "commit invalid lifecycle artifact"
git -C "$LIFECYCLE_ROOT" show "$LIFECYCLE_BASE:$LIFECYCLE_WORK" >"$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
write_nul "$TMP_DIR/lifecycle-committed-artifact-paths.nul" "$LIFECYCLE_WORK"
write_nul "$TMP_DIR/lifecycle-committed-artifact-committed.nul" "$LIFECYCLE_WORK"
write_nul "$TMP_DIR/lifecycle-committed-artifact-unstaged.nul" "$LIFECYCLE_WORK"
: >"$TMP_DIR/lifecycle-committed-artifact-surfaces"
run_committed_artifact_shadow() {
  (
    cd "$LIFECYCLE_ROOT"
    PINPOP_ROOT_DIR="$LIFECYCLE_ROOT" \
    PINPOP_COMMITTED_DATASET="$TMP_DIR/lifecycle-committed-artifact-committed.nul" \
    PINPOP_STAGED_DATASET="$LIFECYCLE_EMPTY" \
    PINPOP_UNSTAGED_DATASET="$TMP_DIR/lifecycle-committed-artifact-unstaged.nul" \
    PINPOP_UNTRACKED_DATASET="$LIFECYCLE_EMPTY" \
      run_local_lifecycle_validator "$LIFECYCLE_BASE" \
        "$TMP_DIR/lifecycle-committed-artifact-paths.nul" \
        "$TMP_DIR/lifecycle-committed-artifact-surfaces" established
  )
}
expect_fail "committed lifecycle artifact cannot be hidden by base-looking worktree bytes" \
  "committed lifecycle artifact must equal its index and worktree snapshots" \
  run_committed_artifact_shadow

EXECUTION_SHADOW_ROOT="$TMP_DIR/lifecycle-execution-shadow"
init_repo "$EXECUTION_SHADOW_ROOT"
mkdir -p "$EXECUTION_SHADOW_ROOT/docs/executions/demo" "$EXECUTION_SHADOW_ROOT/scripts/harness"
cp "$ROOT_DIR/scripts/harness/legacy-compatibility.mjs" "$EXECUTION_SHADOW_ROOT/scripts/harness/"
printf '%s\n' 'Status: Prepared' >"$EXECUTION_SHADOW_ROOT/docs/executions/demo/run.md"
commit_all "$EXECUTION_SHADOW_ROOT" "prepare execution record"
EXECUTION_SHADOW_BASE="$(git -C "$EXECUTION_SHADOW_ROOT" rev-parse HEAD)"
printf '%s\n' 'Status: Approved' >"$EXECUTION_SHADOW_ROOT/docs/executions/demo/run.md"
commit_all "$EXECUTION_SHADOW_ROOT" "commit invalid execution transition"
git -C "$EXECUTION_SHADOW_ROOT" show \
  "$EXECUTION_SHADOW_BASE:docs/executions/demo/run.md" \
  >"$EXECUTION_SHADOW_ROOT/docs/executions/demo/run.md"
write_nul "$TMP_DIR/lifecycle-execution-shadow-paths.nul" docs/executions/demo/run.md
write_nul "$TMP_DIR/lifecycle-execution-shadow-committed.nul" docs/executions/demo/run.md
write_nul "$TMP_DIR/lifecycle-execution-shadow-unstaged.nul" docs/executions/demo/run.md
: >"$TMP_DIR/lifecycle-execution-shadow-empty"
run_execution_artifact_shadow() {
  (
    cd "$EXECUTION_SHADOW_ROOT"
    PINPOP_ROOT_DIR="$EXECUTION_SHADOW_ROOT" \
    PINPOP_COMMITTED_DATASET="$TMP_DIR/lifecycle-execution-shadow-committed.nul" \
    PINPOP_STAGED_DATASET="$LIFECYCLE_EMPTY" \
    PINPOP_UNSTAGED_DATASET="$TMP_DIR/lifecycle-execution-shadow-unstaged.nul" \
    PINPOP_UNTRACKED_DATASET="$LIFECYCLE_EMPTY" \
      run_local_lifecycle_validator "$EXECUTION_SHADOW_BASE" \
        "$TMP_DIR/lifecycle-execution-shadow-paths.nul" \
        "$TMP_DIR/lifecycle-execution-shadow-empty" established
  )
}
expect_fail "committed execution artifact cannot be hidden by base-looking worktree bytes" \
  "committed lifecycle artifact must equal its index and worktree snapshots" \
  run_execution_artifact_shadow

prepare_work_candidate pending-review
commit_all "$LIFECYCLE_ROOT" "implement source"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE"
commit_all "$LIFECYCLE_ROOT" "record verifier evidence"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_pass "reviewer-required verifier snapshot may remain Pending" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE" Pass fixture-reviewer 2026-08-30T00:20:00Z
commit_all "$LIFECYCLE_ROOT" "record reviewer evidence"
expect_pass "reviewer completion preserves verifier snapshot" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_work_candidate reviewer-body-collision
commit_all "$LIFECYCLE_ROOT" "implement source for reviewer collision"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE"
commit_all "$LIFECYCLE_ROOT" "record verifier evidence for reviewer collision"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE" Pass fixture-reviewer 2026-08-30T00:20:00Z
sed -i.bak \
  's/Review result: work scope body must remain unchanged./Review result: reviewer changed contractual body./' \
  "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK.bak"
commit_all "$LIFECYCLE_ROOT" "tamper field-like body during reviewer completion"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_fail "reviewer allowlist does not mask field-like lines in immutable body" \
  "reviewer transition changed content outside the exact review allowlist" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_work_candidate same-verifier-reviewer
commit_all "$LIFECYCLE_ROOT" "implement source for actor independence"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE"
commit_all "$LIFECYCLE_ROOT" "record verifier evidence for actor independence"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE" Pass fixture-verifier 2026-08-30T00:20:00Z
commit_all "$LIFECYCLE_ROOT" "reuse verifier as reviewer"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_fail "reviewer actor must differ from verifier actor" \
  "reviewer must differ from verifier" run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_work_candidate verifier-only verifier
commit_all "$LIFECYCLE_ROOT" "implement verifier-only source"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE" N/A N/A N/A
commit_all "$LIFECYCLE_ROOT" "record verifier-only evidence"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_pass "verifier-only work completes with canonical N/A review metadata" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_work_candidate mixed-evidence
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE"
commit_all "$LIFECYCLE_ROOT" "mix source and verifier evidence"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_fail "verifier evidence commit cannot include source" "may change only the target work item" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_work_candidate source-after-evidence
commit_all "$LIFECYCLE_ROOT" "implement source"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE"
commit_all "$LIFECYCLE_ROOT" "record verifier evidence"
printf '%s\n' 'export const demo = false;' >"$LIFECYCLE_ROOT/$LIFECYCLE_SOURCE"
commit_all "$LIFECYCLE_ROOT" "change source after evidence"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_fail "source after verifier evidence requires branch reconstruction" "source or unrelated path changed after verifier evidence" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_nonsmall_work_candidate committed-evidence-reset
commit_all "$LIFECYCLE_ROOT" "implement source before forbidden reset"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE"
commit_all "$LIFECYCLE_ROOT" "record evidence before forbidden reset"
write_lifecycle_work "$LIFECYCLE_ROOT" Planned
commit_all "$LIFECYCLE_ROOT" "commit forbidden evidence reset"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_SOURCE"
expect_fail "non-small Work evidence reset cannot hide behind a final Planned snapshot" \
  "Planned work cannot contain committed evidence or reset transitions" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_work_candidate static-contract
commit_all "$LIFECYCLE_ROOT" "implement source"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE"
sed -i.bak 's#Path scope: frontend/apps/web/src/#Path scope: frontend/apps/web/#' "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK.bak"
commit_all "$LIFECYCLE_ROOT" "alter static contract with evidence"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_fail "verifier transition rejects static contract drift" "static contract changed" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_work_candidate invalid-date
commit_all "$LIFECYCLE_ROOT" "implement source"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE"
sed -i.bak 's/2026-08-30T00:10:00Z/2026-02-31T00:10:00Z/' "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK.bak"
commit_all "$LIFECYCLE_ROOT" "record invalid verifier timestamp"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_fail "calendar-invalid evidence timestamp fails" "" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_work_candidate duplicate-verification-result
commit_all "$LIFECYCLE_ROOT" "implement source for duplicate result"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE"
node - "$LIFECYCLE_ROOT/$LIFECYCLE_WORK" <<'JS'
const fs = require('fs');
const path = process.argv[2];
const source = fs.readFileSync(path, 'utf8');
fs.writeFileSync(path, source.replace('Result: Pass\n\n- Command:', 'Result: Pass\nResult: Fail\n\n- Command:'));
JS
commit_all "$LIFECYCLE_ROOT" "record contradictory verifier result"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_fail "verification evidence requires exactly one Result line" \
  "must contain exactly one Result: Pass" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_work_candidate contradictory-review-na verifier
commit_all "$LIFECYCLE_ROOT" "implement verifier-only source for result shape"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE" N/A N/A N/A
node - "$LIFECYCLE_ROOT/$LIFECYCLE_WORK" <<'JS'
const fs = require('fs');
const path = process.argv[2];
const source = fs.readFileSync(path, 'utf8');
fs.writeFileSync(path, source.replace('Result: N/A\n\n- Finding: N/A', 'Result: N/A\nResult: Pass\n\n- Finding: N/A'));
JS
commit_all "$LIFECYCLE_ROOT" "record contradictory N/A review result"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_fail "verifier-only review evidence keeps exact canonical N/A shape" \
  "must contain exactly one Result: N/A" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

run_integrated_work_push() {
  (
    cd "$LIFECYCLE_ROOT"
    PINPOP_ROOT_DIR="$LIFECYCLE_ROOT" \
    PINPOP_PR_BASE_BRANCH='' \
    PINPOP_PUSH_BRANCH=develop \
    PINPOP_REF_CREATED=false \
    PINPOP_COMMITTED_DATASET="$LIFECYCLE_PATHS" \
    PINPOP_STAGED_DATASET="$LIFECYCLE_EMPTY" \
    PINPOP_UNSTAGED_DATASET="$LIFECYCLE_EMPTY" \
    PINPOP_UNTRACKED_DATASET="$LIFECYCLE_EMPTY" \
      node "$LIFECYCLE_VALIDATOR" "$LIFECYCLE_BASE" \
        "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES" established
  )
}

prepare_work_candidate integrated-squash
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$LIFECYCLE_BASE" Pass fixture-reviewer 2026-08-30T00:20:00Z
commit_all "$LIFECYCLE_ROOT" "squash integrated source and evidence"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_pass "trusted develop push accepts a complete squash-integrated work snapshot" \
  run_integrated_work_push

prepare_work_candidate integrated-squash-after-tip-advance
INTEGRATED_PRIOR_V="$LIFECYCLE_BASE"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_BASE" "$INTEGRATED_PRIOR_V" Pass fixture-reviewer 2026-08-30T00:20:00Z
git -C "$LIFECYCLE_ROOT" stash push -qu -m integrated-candidate
printf '%s\n' upstream >"$LIFECYCLE_ROOT/upstream.txt"
commit_all "$LIFECYCLE_ROOT" "advance develop before squash integration"
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
git -C "$LIFECYCLE_ROOT" stash pop -q
commit_all "$LIFECYCLE_ROOT" "squash integrated source and old-V evidence after develop advance"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
expect_pass "trusted develop push accepts old-V evidence after unrelated first-parent tip advance" \
  run_integrated_work_push

prepare_work_candidate integrated-planned
commit_all "$LIFECYCLE_ROOT" "integrate source without evidence"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_SOURCE"
expect_pass "trusted develop push accepts independent small despite overlapping Planned work" \
  assert_lifecycle_phase small run_integrated_work_push

prepare_nonsmall_work_candidate integrated-nonsmall-planned
commit_all "$LIFECYCLE_ROOT" "integrate non-small without evidence"
expect_fail "trusted develop push still rejects non-small source under Planned work" \
  "trusted push cannot integrate scoped source while work remains Planned" \
  run_integrated_work_push

prepare_lifecycle_fixture rebase-stale
printf '%s\n' upstream >"$LIFECYCLE_ROOT/upstream.txt"
commit_all "$LIFECYCLE_ROOT" "advance comparison base"
LIFECYCLE_REBASED_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
LIFECYCLE_BASE="$LIFECYCLE_REBASED_BASE"
printf '%s\n' 'export const demo = true;' >"$LIFECYCLE_ROOT/$LIFECYCLE_SOURCE"
commit_all "$LIFECYCLE_ROOT" "implement on advanced base"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_APPROVED_REF" "$LIFECYCLE_APPROVED_REF"
commit_all "$LIFECYCLE_ROOT" "retain stale pre-rebase evidence base"
LIFECYCLE_PATHS="$TMP_DIR/lifecycle-rebase-stale-paths.nul"
LIFECYCLE_SURFACES="$TMP_DIR/lifecycle-rebase-stale-surfaces"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
printf '%s\n' web >"$LIFECYCLE_SURFACES"
expect_fail "comparison-base change rejects evidence bound to the old V" \
  "Verification base ref must equal exact comparison base V" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_lifecycle_fixture rebase-rebuilt
printf '%s\n' upstream >"$LIFECYCLE_ROOT/upstream.txt"
commit_all "$LIFECYCLE_ROOT" "advance comparison base"
LIFECYCLE_REBASED_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
LIFECYCLE_BASE="$LIFECYCLE_REBASED_BASE"
printf '%s\n' 'export const demo = true;' >"$LIFECYCLE_ROOT/$LIFECYCLE_SOURCE"
commit_all "$LIFECYCLE_ROOT" "rebuild source branch on advanced base"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_APPROVED_REF" "$LIFECYCLE_REBASED_BASE"
commit_all "$LIFECYCLE_ROOT" "record rebuilt evidence at new V"
LIFECYCLE_PATHS="$TMP_DIR/lifecycle-rebase-rebuilt-paths.nul"
LIFECYCLE_SURFACES="$TMP_DIR/lifecycle-rebase-rebuilt-surfaces"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
printf '%s\n' web >"$LIFECYCLE_SURFACES"
expect_pass "branch reconstruction binds fresh evidence to the new V" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_lifecycle_fixture trusted-tip-only
LIFECYCLE_MAIN_BRANCH="$(git -C "$LIFECYCLE_ROOT" branch --show-current)"
git -C "$LIFECYCLE_ROOT" checkout -qb trusted-tip
printf '%s\n' trusted-tip >"$LIFECYCLE_ROOT/trusted-tip.txt"
commit_all "$LIFECYCLE_ROOT" "advance trusted endpoint only"
LIFECYCLE_TRUSTED_TIP="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
git -C "$LIFECYCLE_ROOT" checkout -q "$LIFECYCLE_MAIN_BRANCH"
printf '%s\n' 'export const demo = true;' >"$LIFECYCLE_ROOT/$LIFECYCLE_SOURCE"
commit_all "$LIFECYCLE_ROOT" "implement candidate with unchanged merge base"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_APPROVED_REF" "$LIFECYCLE_APPROVED_REF"
commit_all "$LIFECYCLE_ROOT" "record evidence at unchanged comparison base"
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" merge-base "$LIFECYCLE_TRUSTED_TIP" HEAD)"
write_nul "$TMP_DIR/lifecycle-trusted-tip-only-paths.nul" "$LIFECYCLE_WORK" "$LIFECYCLE_SOURCE"
printf '%s\n' web >"$TMP_DIR/lifecycle-trusted-tip-only-surfaces"
expect_pass "trusted endpoint tip-only advance keeps evidence when V is unchanged" \
  run_lifecycle_paths "$TMP_DIR/lifecycle-trusted-tip-only-paths.nul" "$TMP_DIR/lifecycle-trusted-tip-only-surfaces"

for mutation in delete body; do
  prepare_nonsmall_work_candidate "domain-review-$mutation"
  mutate_lifecycle_domain_review "$LIFECYCLE_ROOT" "$mutation"
  write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_SOURCE" docs/specs/features/demo/spec.md
  expect_fail "Work cannot $mutation approved optional Domain Review" \
    'artifact-only phase contains unrelated path' run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"
done

prepare_spec_reapproval() {
  local name="$1"
  prepare_lifecycle_fixture "spec-$name"
  LIFECYCLE_SPEC="docs/specs/features/demo/spec.md"
  sed -i.bak \
    -e 's/Approved at: 2026-08-30T00:00:00Z/Approved at: 2026-08-30T01:00:00Z/' \
    -e 's/Approval reference: fixture-approval/Approval reference: fixture-reapproval/' \
    "$LIFECYCLE_ROOT/$LIFECYCLE_SPEC"
  rm "$LIFECYCLE_ROOT/$LIFECYCLE_SPEC.bak"
  sed -i.bak 's/Status: Planned/Status: Superseded/' "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
  rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK.bak"
  printf '%s\n' \
    '' \
    '## Supersession' \
    'Superseded reason: replacement plan removes this work' \
    'Replan approval: fixture-reapproval' \
    'Superseded at: 2026-08-30T01:00:00Z' >>"$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
  printf '%s\n' '' '## Verification Plan' \
    'Validation contract: spec-impact-v1' '' \
    '| Phase | Work ID | Targets |' '| --- | --- | --- |' '| closure | N/A | none |' \
    '## Work Items' '- `web-work`' >>"$LIFECYCLE_ROOT/$LIFECYCLE_SPEC"
  LIFECYCLE_PATHS="$TMP_DIR/lifecycle-spec-$name-paths.nul"
  LIFECYCLE_SURFACES="$TMP_DIR/lifecycle-spec-$name-surfaces"
  write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_SPEC" "$LIFECYCLE_WORK"
  : >"$LIFECYCLE_SURFACES"
}

prepare_spec_reapproval valid-supersession
expect_pass "material reapproval preserves the bounded Planned to Superseded transition" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_lifecycle_fixture domain-review-reapproval
LIFECYCLE_SPEC=docs/specs/features/demo/spec.md
mutate_lifecycle_domain_review "$LIFECYCLE_ROOT" delete
sed -i.bak \
  -e 's/Approved at: 2026-08-30T00:00:00Z/Approved at: 2026-08-30T01:00:00Z/' \
  -e 's/Approval reference: fixture-approval/Approval reference: fixture-reapproval/' \
  "$LIFECYCLE_ROOT/$LIFECYCLE_SPEC"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_SPEC.bak"
printf '%s\n' '## Verification Plan' 'Validation contract: spec-impact-v1' '' \
  '| Phase | Work ID | Targets |' '| --- | --- | --- |' \
  '| work | web-work | none |' '| closure | N/A | none |' \
  '## Work Items' '- `web-work`' >>"$LIFECYCLE_ROOT/$LIFECYCLE_SPEC"
LIFECYCLE_PATHS="$TMP_DIR/domain-review-reapproval.nul"
LIFECYCLE_SURFACES="$TMP_DIR/domain-review-reapproval-surfaces"
write_nul "$LIFECYCLE_PATHS" "$LIFECYCLE_SPEC"
: >"$LIFECYCLE_SURFACES"
expect_pass 'fresh material reapproval may remove optional Domain Review and keep Planned Work' \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_spec_reapproval missing-validation-declaration
sed -i.bak '/^## Verification Plan$/,$d' "$LIFECYCLE_ROOT/$LIFECYCLE_SPEC"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_SPEC.bak"
expect_fail "material reapproval cannot retain no-marker execution authority" \
  'spec approval/reapproval requires spec-impact-v1 declaration' \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_spec_reapproval supersession-static-drift
sed -i.bak 's#Path scope: frontend/apps/web/src/#Path scope: frontend/apps/web/#' "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK.bak"
expect_fail "Superseded transition cannot rewrite static work contract" \
  "may change only Status and append ## Supersession" \
  run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_spec_reapproval supersession-approval
sed -i.bak 's/Replan approval: fixture-reapproval/Replan approval: different-approval/' "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK.bak"
expect_fail "Superseded transition binds the fresh spec approval" \
  "Replan approval must equal" run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_spec_reapproval supersession-time
sed -i.bak 's/Superseded at: 2026-08-30T01:00:00Z/Superseded at: 2026-08-30T00:59:59Z/' "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK.bak"
expect_fail "Superseded transition cannot predate fresh approval" \
  "must not be earlier" run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_spec_reapproval deleted-base-work
rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
expect_fail "material reapproval cannot delete a base work item" \
  "spec phase cannot delete work item" run_lifecycle_paths "$LIFECYCLE_PATHS" "$LIFECYCLE_SURFACES"

prepare_lifecycle_fixture spec-completed-lineage
printf '%s\n' 'export const demo = true;' >"$LIFECYCLE_ROOT/$LIFECYCLE_SOURCE"
commit_all "$LIFECYCLE_ROOT" "implement historical source"
write_lifecycle_work "$LIFECYCLE_ROOT" Implemented "$LIFECYCLE_APPROVED_REF" "$LIFECYCLE_APPROVED_REF"
commit_all "$LIFECYCLE_ROOT" "record historical completed evidence"
write_lifecycle_work "$LIFECYCLE_ROOT" Planned
commit_all "$LIFECYCLE_ROOT" "restore planned snapshot for fixture"
LIFECYCLE_BASE="$(git -C "$LIFECYCLE_ROOT" rev-parse HEAD)"
LIFECYCLE_SPEC="docs/specs/features/demo/spec.md"
sed -i.bak \
  -e 's/Approved at: 2026-08-30T00:00:00Z/Approved at: 2026-08-30T01:00:00Z/' \
  -e 's/Approval reference: fixture-approval/Approval reference: fixture-reapproval/' \
  "$LIFECYCLE_ROOT/$LIFECYCLE_SPEC"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_SPEC.bak"
sed -i.bak 's/Status: Planned/Status: Superseded/' "$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
rm "$LIFECYCLE_ROOT/$LIFECYCLE_WORK.bak"
printf '%s\n' '' '## Supersession' \
  'Superseded reason: replacement plan removes this work' \
  'Replan approval: fixture-reapproval' \
  'Superseded at: 2026-08-30T01:00:00Z' >>"$LIFECYCLE_ROOT/$LIFECYCLE_WORK"
write_nul "$TMP_DIR/lifecycle-spec-completed-paths.nul" "$LIFECYCLE_SPEC" "$LIFECYCLE_WORK"
: >"$TMP_DIR/lifecycle-spec-completed-surfaces"
expect_fail "work with prior completed first-parent evidence cannot become Superseded" \
  "prior completed first-parent lineage cannot become Superseded" \
  run_lifecycle_paths "$TMP_DIR/lifecycle-spec-completed-paths.nul" "$TMP_DIR/lifecycle-spec-completed-surfaces"

write_closure_work() {
  local root="$1" id="$2" status="$3" depends="$4" merged_ref="$5"
  mkdir -p "$root/docs/specs/features/demo/work-items"
  printf '%s\n' \
    "# Work Item: $id" \
    "Status: $status" \
    'Feature slug: `demo`' \
    "Work ID: \`$id\`" \
    "Approved spec ref: ${CLOSURE_APPROVED_REF:-TODO}" \
    'Surfaces: web' \
    "Path scope: frontend/apps/web/src/$id/" \
    'Acceptance criteria: AC1' \
    "Depends on: $depends" \
    'Owner: fixture-owner' \
    "Merged ref: $merged_ref" \
    'Verification base ref: fixture-base' \
    'Verification result: Pass' \
    'Verified by: fixture-verifier' \
    'Verified at: 2026-08-30T00:10:00Z' \
    'Review result: Pass' \
    'Reviewed by: fixture-reviewer' \
    'Reviewed at: 2026-08-30T00:20:00Z' \
    '## Scope' \
    "Implement $id." \
    'Merged ref: work body must remain unchanged.' \
    '## Merge Safety' \
    'Preserve evidence.' \
    '## Verification Plan' \
    'Run scoped checks.' \
    '## Verification Results' \
    'Result: Pass' \
    '- Command: scoped fixture' \
    '  - Result: Pass' \
    '## Review Results' \
    'Result: Pass' \
    '- Finding: None' >"$root/docs/specs/features/demo/work-items/$id.md"
}

prepare_closure_fixture() {
  local name="$1" reverse="$2" outside_scope="${3:-false}"
  CLOSURE_APPROVED_REF=TODO
  CLOSURE_ROOT="$TMP_DIR/closure-$name"
  init_repo "$CLOSURE_ROOT"
  mkdir -p "$CLOSURE_ROOT/scripts/harness"
  cp "$ROOT_DIR/scripts/harness/legacy-compatibility.mjs" "$CLOSURE_ROOT/scripts/harness/"
  printf '%s\n' initial >"$CLOSURE_ROOT/README.md"
  commit_all "$CLOSURE_ROOT" "initial"
  write_lifecycle_spec "$CLOSURE_ROOT"
  printf '%s\n' '## Work Items' '- `a-work`' '- `b-work`' >>"$CLOSURE_ROOT/docs/specs/features/demo/spec.md"
  if [ "$reverse" = "true" ]; then
    write_closure_work "$CLOSURE_ROOT" a-work Planned b-work TODO
    write_closure_work "$CLOSURE_ROOT" b-work Planned N/A TODO
  else
    write_closure_work "$CLOSURE_ROOT" a-work Planned N/A TODO
    write_closure_work "$CLOSURE_ROOT" b-work Planned a-work TODO
  fi
  commit_all "$CLOSURE_ROOT" "approve closure fixture"
  CLOSURE_APPROVED_REF="$(git -C "$CLOSURE_ROOT" rev-parse HEAD)"
  if [ "$outside_scope" = true ]; then
    printf '%s\n' 'undeclared Work source' >"$CLOSURE_ROOT/README.md"
  fi
  if [ "$reverse" = "true" ]; then
    write_closure_work "$CLOSURE_ROOT" a-work Implemented b-work TODO
  else
    write_closure_work "$CLOSURE_ROOT" a-work Implemented N/A TODO
  fi
  commit_all "$CLOSURE_ROOT" "merge a work"
  CLOSURE_A_REF="$(git -C "$CLOSURE_ROOT" rev-parse HEAD)"
  if [ "$reverse" = "true" ]; then
    write_closure_work "$CLOSURE_ROOT" b-work Implemented N/A TODO
  else
    write_closure_work "$CLOSURE_ROOT" b-work Implemented a-work TODO
  fi
  commit_all "$CLOSURE_ROOT" "merge b work"
  CLOSURE_B_REF="$(git -C "$CLOSURE_ROOT" rev-parse HEAD)"
  write_pre_v2_mixed_cohort "$CLOSURE_ROOT"
  commit_all "$CLOSURE_ROOT" "retain mixed pre-v2 cohort before closure"
  CLOSURE_BASE="$(git -C "$CLOSURE_ROOT" rev-parse HEAD)"
  if [ "$reverse" = "true" ]; then
    write_closure_work "$CLOSURE_ROOT" a-work Merged b-work "$CLOSURE_A_REF"
  else
    write_closure_work "$CLOSURE_ROOT" a-work Merged N/A "$CLOSURE_A_REF"
  fi
  if [ "$reverse" = "true" ]; then
    write_closure_work "$CLOSURE_ROOT" b-work Merged N/A "$CLOSURE_B_REF"
  else
    write_closure_work "$CLOSURE_ROOT" b-work Merged a-work "$CLOSURE_B_REF"
  fi
  node - "$CLOSURE_ROOT/docs/specs/features/demo/spec.md" "$CLOSURE_BASE" <<'JS'
const fs = require('fs');
const [path, base] = process.argv.slice(2);
let source = fs.readFileSync(path, 'utf8');
source = source.replace('Status: Approved', 'Status: Reviewed')
  .replace('Implementation ref: TODO', `Implementation ref: ${base}`)
  .replace('Review result: Pending', 'Review result: Pass')
  .replace('Reviewed by: TODO', 'Reviewed by: closure-reviewer')
  .replace('Reviewed at: TODO', 'Reviewed at: 2026-08-30T00:40:00Z')
  .replace('- [ ] AC1:', '- [x] AC1:')
  .replace('Result: Pending\nBase ref: TODO', `Result: Pass\nBase ref: ${base}\n- Command: full aggregate\n  - Result: Pass`)
  .replace('Verdict: Pending', 'Verdict: Pass\n- AC1: Pass - integrated fixture');
fs.writeFileSync(path, source);
JS
  printf '%s\n' \
    '# Review: Demo' \
    'Status: Complete' \
    'Result: Pass' \
    'Feature slug: `demo`' \
    "Base ref: $CLOSURE_BASE" \
    "Implementation ref: $CLOSURE_BASE" \
    '## Findings' \
    '- None' >"$CLOSURE_ROOT/docs/specs/features/demo/review.md"
  CLOSURE_PATHS="$TMP_DIR/closure-$name-paths.nul"
  CLOSURE_SURFACES="$TMP_DIR/closure-$name-surfaces"
  CLOSURE_EMPTY="$TMP_DIR/closure-$name-empty.nul"
  write_nul "$CLOSURE_PATHS" \
    docs/specs/features/demo/review.md \
    docs/specs/features/demo/spec.md \
    docs/specs/features/demo/work-items/a-work.md \
    docs/specs/features/demo/work-items/b-work.md
  : >"$CLOSURE_SURFACES"
  write_nul "$CLOSURE_EMPTY"
}

run_closure_fixture() {
  (
    cd "$CLOSURE_ROOT"
    PINPOP_ROOT_DIR="$CLOSURE_ROOT" \
    PINPOP_STAGED_DATASET="$CLOSURE_EMPTY" \
    PINPOP_UNSTAGED_DATASET="$CLOSURE_EMPTY" \
    PINPOP_UNTRACKED_DATASET="$CLOSURE_EMPTY" \
      run_local_lifecycle_validator "$CLOSURE_BASE" "$CLOSURE_PATHS" "$CLOSURE_SURFACES" established
  )
}

run_closure_with_endpoint() {
  local endpoint="$1"
  (
    cd "$CLOSURE_ROOT"
    PINPOP_ROOT_DIR="$CLOSURE_ROOT" \
    PINPOP_TRUSTED_ENDPOINT="$endpoint" \
    PINPOP_STAGED_DATASET="$CLOSURE_EMPTY" \
    PINPOP_UNSTAGED_DATASET="$CLOSURE_EMPTY" \
    PINPOP_UNTRACKED_DATASET="$CLOSURE_EMPTY" \
      run_local_lifecycle_validator "$CLOSURE_BASE" "$CLOSURE_PATHS" "$CLOSURE_SURFACES" established
  )
}

run_integrated_closure_push() {
  local endpoint="$1"
  (
    cd "$CLOSURE_ROOT"
    PINPOP_ROOT_DIR="$CLOSURE_ROOT" \
    PINPOP_TRUSTED_ENDPOINT="$endpoint" \
    PINPOP_PR_BASE_BRANCH='' \
    PINPOP_PUSH_BRANCH=develop \
    PINPOP_REF_CREATED=false \
    PINPOP_COMMITTED_DATASET="$CLOSURE_PATHS" \
    PINPOP_STAGED_DATASET="$CLOSURE_EMPTY" \
    PINPOP_UNSTAGED_DATASET="$CLOSURE_EMPTY" \
    PINPOP_UNTRACKED_DATASET="$CLOSURE_EMPTY" \
      node "$LIFECYCLE_VALIDATOR" "$CLOSURE_BASE" "$CLOSURE_PATHS" "$CLOSURE_SURFACES" established
  )
}

prepare_closure_fixture dependency-order false
expect_pass "closure accepts dependency merged before dependent work" run_closure_fixture
expect_pass "latest-base closure preserves unrelated Implemented and Planned cohort bytes" \
  assert_pre_v2_cohort_unchanged "$CLOSURE_ROOT" "$CLOSURE_BASE"

prepare_closure_fixture outside-scope false true
expect_fail "standalone no-marker closure rejects historical source outside Work scope" \
  "merged source is outside the immutable Work scope" run_closure_fixture

prepare_closure_fixture latest-trusted-base false
CLOSURE_OLD_BASE="$CLOSURE_BASE"
CLOSURE_BRANCH="$(git -C "$CLOSURE_ROOT" branch --show-current)"
git -C "$CLOSURE_ROOT" stash push -qu -m stale-closure-candidate
git -C "$CLOSURE_ROOT" checkout -qb trusted-closure-tip "$CLOSURE_OLD_BASE"
printf '%s\n' unrelated >"$CLOSURE_ROOT/upstream.txt"
commit_all "$CLOSURE_ROOT" "advance trusted develop before closure"
CLOSURE_TRUSTED_TIP="$(git -C "$CLOSURE_ROOT" rev-parse HEAD)"
git -C "$CLOSURE_ROOT" checkout -q "$CLOSURE_BRANCH"
git -C "$CLOSURE_ROOT" stash pop -q
expect_pass "in-flight legacy closure retains E after trusted D advances" \
  run_closure_with_endpoint "$CLOSURE_TRUSTED_TIP"

git -C "$CLOSURE_ROOT" stash push -qu -m rebase-closure-candidate
git -C "$CLOSURE_ROOT" merge -q --ff-only trusted-closure-tip
git -C "$CLOSURE_ROOT" stash pop -q
CLOSURE_BASE="$CLOSURE_TRUSTED_TIP"
expect_pass "rebased closure preserves historical E evidence" \
  run_closure_with_endpoint "$CLOSURE_TRUSTED_TIP"
commit_all "$CLOSURE_ROOT" "squash integrate latest-base closure"
expect_pass "trusted develop push accepts the integrated latest-base closure" \
  run_integrated_closure_push "$CLOSURE_TRUSTED_TIP"

for mutation in delete body; do
  prepare_closure_fixture "domain-review-$mutation" false
  mutate_lifecycle_domain_review "$CLOSURE_ROOT" "$mutation"
  expect_fail "Closure cannot $mutation approved optional Domain Review" \
    'closure changed the Approved contract' run_closure_fixture
done

prepare_closure_fixture spec-body-collision false
sed -i.bak \
  's/Status: contract body must remain unchanged./Status: closure changed contractual body./' \
  "$CLOSURE_ROOT/docs/specs/features/demo/spec.md"
rm "$CLOSURE_ROOT/docs/specs/features/demo/spec.md.bak"
expect_fail "closure spec allowlist does not mask field-like contract lines" \
  "closure changed the Approved contract" run_closure_fixture

prepare_closure_fixture work-body-collision false
sed -i.bak \
  's/Merged ref: work body must remain unchanged./Merged ref: closure changed evidence body./' \
  "$CLOSURE_ROOT/docs/specs/features/demo/work-items/a-work.md"
rm "$CLOSURE_ROOT/docs/specs/features/demo/work-items/a-work.md.bak"
expect_fail "closure work allowlist does not mask field-like evidence lines" \
  "closure changed immutable work evidence" run_closure_fixture

prepare_closure_fixture fenced-heading-collision false
sed -i.bak \
  's/Status: fenced body must remain unchanged./Status: closure changed fenced contractual body./' \
  "$CLOSURE_ROOT/docs/specs/features/demo/spec.md"
rm "$CLOSURE_ROOT/docs/specs/features/demo/spec.md.bak"
expect_fail "closure allowlist ignores fenced heading-like examples" \
  "closure changed the Approved contract" run_closure_fixture

prepare_closure_fixture checkbox-body-collision false
sed -i.bak \
  's/- \[ \] AC1: noncontract checkbox-like body must remain unchanged./- [x] AC1: noncontract checkbox-like body must remain unchanged./' \
  "$CLOSURE_ROOT/docs/specs/features/demo/spec.md"
rm "$CLOSURE_ROOT/docs/specs/features/demo/spec.md.bak"
expect_fail "closure checkbox normalization is limited to Acceptance Criteria" \
  "closure changed the Approved contract" run_closure_fixture

prepare_closure_fixture reverse-dependency true
expect_fail "closure rejects dependent work merged before its dependency" "" run_closure_fixture

TERMINAL_ROOT="$TMP_DIR/lifecycle-terminal"
init_repo "$TERMINAL_ROOT"
mkdir -p "$TERMINAL_ROOT/scripts/harness"
cp "$ROOT_DIR/scripts/harness/legacy-compatibility.mjs" "$TERMINAL_ROOT/scripts/harness/"
write_lifecycle_spec "$TERMINAL_ROOT" Reviewed
write_lifecycle_work "$TERMINAL_ROOT" Implemented TODO TODO
commit_all "$TERMINAL_ROOT" "reviewed terminal tree"
TERMINAL_BASE="$(git -C "$TERMINAL_ROOT" rev-parse HEAD)"
printf '%s\n' tamper >>"$TERMINAL_ROOT/docs/specs/features/demo/work-items/web-work.md"
write_nul "$TERMINAL_ROOT/paths.nul" docs/specs/features/demo/work-items/web-work.md
: >"$TERMINAL_ROOT/surfaces"
write_nul "$TERMINAL_ROOT/empty.nul"
run_terminal_mutation() {
  (
    cd "$TERMINAL_ROOT"
    PINPOP_ROOT_DIR="$TERMINAL_ROOT" run_local_lifecycle_validator \
      "$TERMINAL_BASE" "$TERMINAL_ROOT/paths.nul" "$TERMINAL_ROOT/surfaces" established
  )
}
expect_fail "base-Reviewed feature tree is opaque and immutable" "base-Reviewed feature tree is immutable" run_terminal_mutation
