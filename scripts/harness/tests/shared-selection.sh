#!/usr/bin/env bash

expect_pass "Shared source snapshots, exact path floors and export authority" \
  node --input-type=module - "$ROOT_DIR" "$TMP_DIR" <<'JS'
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync, readFileSync, symlinkSync, renameSync, unlinkSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { pathToFileURL } from 'node:url';
const [harnessRoot, temp] = process.argv.slice(2);
const harness = join(harnessRoot, 'scripts/harness');
const { snapshotReader, exportOnly, aggregateIncludesShared } = await import(pathToFileURL(join(harness, 'select-shared-checks.mjs')));
const shared = 'frontend/packages/shared/';
const manifestPath = shared + 'package.json';
const baseRoot = join(temp, 'shared-selection-base');
let count = 0;
function git(root, ...args) { return execFileSync('git', ['-C', root, ...args], { stdio: ['ignore', 'pipe', 'pipe'] }); }
function write(root, path, value) { mkdirSync(dirname(join(root, path)), { recursive: true }); writeFileSync(join(root, path), value); }
function commit(root) { git(root, 'add', '-A'); git(root, '-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid', '-c', 'commit.gpgsign=false', 'commit', '-qm', 'fixture'); }
const manifest = { name: '@pinpop/shared', main: './src/index.ts', types: './src/index.ts', type: 'module', exports: { '.': { types: './src/index.ts', default: './src/index.ts' } }, scripts: { typecheck: 'pnpm --dir ../../apps/web exec tsc --noEmit -p ../../packages/shared/tsconfig.json' } };
mkdirSync(baseRoot);
git(baseRoot, 'init', '-q', '-b', 'develop');
write(baseRoot, manifestPath, JSON.stringify(manifest));
write(baseRoot, shared + 'src/index.ts', 'export const value = 1;\n');
write(baseRoot, shared + 'src/extra.ts', 'export const extra = 1;\n');
write(baseRoot, 'package.json', readFileSync(join(harnessRoot, 'package.json')));
commit(baseRoot);
const base = git(baseRoot, 'rev-parse', 'HEAD').toString().trim();
function fixture() {
  const root = join(temp, `shared-selection-${++count}`);
  execFileSync('git', ['clone', '-q', '--shared', baseRoot, root]);
  return root;
}
function applySource(root, source) {
  if (source === 'committed') commit(root);
  if (source === 'staged') git(root, 'add', '-A');
}
function select(root, expected, comparison = base) {
  const output = join(temp, `shared-selection-output-${count}`);
  mkdirSync(output, { recursive: true });
  const datasets = [
    git(root, 'diff', '--name-only', '-z', '--no-renames', comparison, 'HEAD', '--'),
    git(root, 'diff', '--cached', '--name-only', '-z', '--no-renames', '--'),
    git(root, 'diff', '--name-only', '-z', '--no-renames', '--'),
    git(root, 'ls-files', '--others', '--exclude-standard', '-z'),
  ];
  const values = (raw) => raw.length ? raw.toString().slice(0, -1).split('\0') : [];
  const encode = (paths) => {
    const sorted = [...new Set(paths)].sort((a, b) => Buffer.compare(Buffer.from(a), Buffer.from(b)));
    return sorted.length ? Buffer.from(sorted.join('\0') + '\0') : Buffer.alloc(0);
  };
  const files = datasets.map((raw, index) => { const file = join(output, `source-${index}`); writeFileSync(file, encode(values(raw))); return file; });
  const union = join(output, 'union');
  writeFileSync(union, encode(datasets.flatMap(values)));
  const inputs = ['s0', 'p0', 'm0', 'b0'].map((name) => join(output, name));
  const outputs = ['s', 'p', 'm', 'b', 'plan'].map((name) => join(output, name));
  execFileSync('bash', [join(harness, 'classify-changes.sh'), union, ...inputs]);
  const run = () => {
    execFileSync(process.execPath, [join(harness, 'select-shared-checks.mjs'), 'prepare', root, comparison, union, ...files, ...inputs, ...outputs], {stdio:'pipe'});
    for (const [index, name] of ['committed', 'staged', 'unstaged', 'untracked'].entries()) writeFileSync(join(output, name + '.nul'), readFileSync(files[index]));
    writeFileSync(join(output, 'paths.nul'), readFileSync(union));
    for (const [index, name] of ['surfaces', 'profiles', 'classified-mode', 'classified-breadth'].entries()) writeFileSync(join(output, name), readFileSync(outputs[index]));
    writeFileSync(join(output, 'shared-plan'), readFileSync(outputs[4]));
    execFileSync(process.execPath, [join(harness, 'select-workspace-checks.mjs'), root, comparison, output, 'check'], {stdio:'pipe'});
    for (const [index, name] of ['surfaces', 'profiles', 'classified-mode', 'classified-breadth'].entries()) writeFileSync(outputs[index], readFileSync(join(output, name)));
    writeFileSync(outputs[4], readFileSync(join(output, 'shared-plan')));
  };
  if (expected === 'reject') { assert.throws(run, /verification mapping required/); return { files, output }; }
  run();
  execFileSync(process.execPath, [join(harness, 'validate-classifier-output.mjs'), join(output, 'consumer-surfaces'), ...outputs.slice(1, 4)]);
  const result = outputs.map((file) => readFileSync(file, 'utf8').trim());
  assert.deepEqual(result.slice(1, 4), expected, `case ${count}: ${JSON.stringify(values(readFileSync(union)))}`);
  return { result, files, output };
}
const focused = ['shared-v2', 'scoped', 'focused'];
const frontend = ['shared-v1', 'scoped', 'focused'];
const repository = 'reject';
const matrix = [
  ['src/new.d.ts', focused], ['src/new.test.ts', focused], ['src/new.tsx', frontend],
  ['src/new/fixtures/v2/sample.json', focused], ['src/fixtures.json', frontend],
  ['src/fixtures-old/sample.json', frontend], ['src/myfixtures/sample.json', frontend], ['src/Fixtures/sample.json', frontend],
  ['src/map/user-approved-map-theme-v2.json', frontend], ['src/new/runtime.json', frontend],
  ['src/map/cartography-assets/v9/fixtures/new.ts', frontend],
  ['src/map/user-approved-theme-assets/v9/fixtures/new.json', frontend],
  ['tsconfig.json', frontend], ['vitest.workspace.ts', frontend], ['scripts/generate.ts', frontend], ['README.md', frontend],
  ['scripts/migrate-data.sh', repository], ['src/infra/type.ts', repository], ['src/nested/package.json', repository],
];
for (const source of ['committed', 'staged', 'unstaged', 'untracked']) {
  for (const [suffix, expected] of matrix) {
    const root = fixture();
    let comparison = base;
    if (source === 'unstaged') {
      write(root, shared + suffix, suffix.endsWith('.json') ? '{}' : 'before\n');
      commit(root); comparison = git(root, 'rev-parse', 'HEAD').toString().trim();
    }
    write(root, shared + suffix, suffix.endsWith('.json') ? '{"next":true}' : 'after\n');
    applySource(root, source);
    select(root, expected, comparison);
  }
  const root = fixture();
  const next = structuredClone(manifest);
  next.exports['./extra'] = { types: './src/extra.ts', default: './src/extra.ts' };
  // A manifest tracked in the base cannot be solely untracked. Index deletion is
  // a relevant ineligible snapshot and must not be hidden by its recreation.
  if (source === 'untracked') git(root, 'rm', '--cached', manifestPath);
  write(root, manifestPath, JSON.stringify(next));
  applySource(root, source);
  select(root, source === 'untracked' ? repository : focused);
}
for (const source of ['committed', 'staged', 'unstaged']) {
  for (const suffix of ['src/delete.ts', 'src/fixtures/delete.json', 'src/map/cartography-assets/delete.ts', 'scripts/generate.ts']) {
    const root = fixture();
    write(root, shared + suffix, suffix.endsWith('.json') ? '{}' : 'before\n');
    commit(root);
    const comparison = git(root, 'rev-parse', 'HEAD').toString().trim();
    unlinkSync(join(root, shared, suffix));
    applySource(root, source);
    select(root, suffix.includes('cartography-assets') || suffix.startsWith('scripts/') ? frontend : focused, comparison);
  }
}
for (const [from, to] of [
  ['src/map/cartography-assets/old.json', 'src/fixtures/new.json'],
  ['src/fixtures/old.json', 'src/map/cartography-assets/new.json'],
  ['src/old.ts', 'scripts/new.ts'],
  ['src/runtime.json', 'src/fixtures/new.json'],
]) {
  const root = fixture();
  write(root, shared + from, '{}'); commit(root);
  const comparison = git(root, 'rev-parse', 'HEAD').toString().trim();
  mkdirSync(dirname(join(root, shared, to)), { recursive: true });
  git(root, 'mv', shared + from, shared + to);
  select(root, ['shared-v1\nshared-v2', 'scoped', 'focused'], comparison);
}
// Deletion followed by recreation preserves every representation and old floor.
for (const suffix of ['src/recreate.ts', 'src/map/cartography-assets/recreate.json']) {
  const root = fixture();
  write(root, shared + suffix, '{}'); commit(root);
  const comparison = git(root, 'rev-parse', 'HEAD').toString().trim();
  unlinkSync(join(root, shared, suffix)); commit(root);
  write(root, shared + suffix, '{}');
  select(root, suffix.endsWith('.ts') ? focused : frontend, comparison);
  git(root, 'add', shared + suffix);
  write(root, shared + suffix, '{"latest":true}');
  select(root, suffix.endsWith('.ts') ? focused : frontend, comparison);
}
{
  const root = fixture();
  symlinkSync('index.ts', join(root, shared, 'src/hidden.ts')); commit(root);
  unlinkSync(join(root, shared, 'src/hidden.ts'));
  write(root, shared + 'src/hidden.ts', 'export const x = true;');
  select(root, repository); // current regular cannot hide a committed symlink
}
for (const mutate of [
  (next) => { next.scripts.typecheck = 'true'; },
  (next) => { next.dependencies = {}; },
  (next) => { next.name = 'different'; },
  (next) => { next.exports = null; },
  (next) => { next.exports['./*'] = next.exports['.']; },
  (next) => { next.exports['.'].browser = './src/index.ts'; },
  (next) => { next.exports['.'] = ['./src/index.ts']; },
  ...['../outside.ts', './src/../index.ts', './src/%69ndex.ts', './src\\index.ts', './src/missing.ts', './src/', '/tmp/index.ts']
    .map((target) => (next) => { next.exports['.'].default = target; }),
]) {
  for (const source of ['committed', 'staged', 'unstaged']) {
    const root = fixture();
    const next = structuredClone(manifest); mutate(next);
    write(root, manifestPath, JSON.stringify(next)); applySource(root, source);
    if (source !== 'unstaged') write(root, manifestPath, JSON.stringify(manifest));
    select(root, Object.hasOwn(next, 'dependencies') ? frontend : repository);
  }
}
{
  const root = fixture();
  const next = structuredClone(manifest);
  next.exports['./missing'] = { types: './src/later.ts', default: './src/later.ts' };
  write(root, manifestPath, JSON.stringify(next)); commit(root);
  write(root, shared + 'src/later.ts', 'export const later = true;');
  select(root, repository); // untracked regular target cannot repair HEAD
}
for (const source of ['committed', 'staged', 'unstaged', 'untracked']) {
  const root = fixture();
  if (source === 'unstaged') { write(root, shared + 'src/linked.ts', 'before'); commit(root); }
  const comparison = git(root, 'rev-parse', 'HEAD').toString().trim();
  if (source === 'unstaged') unlinkSync(join(root, shared, 'src/linked.ts'));
  symlinkSync('index.ts', join(root, shared, 'src/linked.ts'));
  applySource(root, source);
  select(root, repository, comparison);
}
for (const ancestor of [false, true]) {
  const root = fixture();
  symlinkSync(ancestor ? 'src' : 'src/index.ts', join(root, shared, 'linked'));
  const next = structuredClone(manifest);
  // Symlink target and ancestor are never eligible even if they resolve inside Shared.
  if (ancestor) {
    symlinkSync('../src', join(root, shared, 'src/linked'));
    next.exports['.'].default = './src/linked/index.ts';
  } else {
    symlinkSync('index.ts', join(root, shared, 'src/linked.ts'));
    next.exports['.'].default = './src/linked.ts';
  }
  write(root, manifestPath, JSON.stringify(next));
  assert.equal(exportOnly(snapshotReader(root), base, ['current']), false);
  select(root, repository);
}
for (const path of ['\ufeff' + shared + 'src/index.ts', 'frontend/packages/shared-other/src/index.ts', 'frontend/packages/unknown/src/index.ts']) {
  const root = fixture(); write(root, path, 'export const x = true;'); select(root, repository);
}
{
  const root = fixture();
  write(root, manifestPath, '{broken');
  const selected = select(root, repository);
  assert.throws(() => execFileSync(process.execPath, [join(harness, 'validate-current-content.mjs'), ...selected.files, root], { stdio: 'pipe' }));
}
{
  const root = fixture();
  assert.equal(aggregateIncludesShared(root), true);
  const next = structuredClone(manifest); next.scripts.typecheck = 'true';
  write(root, manifestPath, JSON.stringify(next));
  assert.equal(aggregateIncludesShared(root), false);
}
// The SDK57 file-system binding is a normal registry dependency, not an
// unregistered local package. Each frozen representation must select Native.
for (const source of ['committed', 'staged', 'unstaged']) {
  const root = fixture(), path = 'frontend/apps/native/package.json';
  const current = JSON.parse(readFileSync(join(harnessRoot, path), 'utf8'));
  const before = structuredClone(current); delete before.dependencies['expo-file-system'];
  write(root, path, JSON.stringify(before)); commit(root);
  const comparison = git(root, 'rev-parse', 'HEAD').toString().trim();
  write(root, path, JSON.stringify(current)); applySource(root, source);
  if (source !== 'unstaged') write(root, path, JSON.stringify(before));
  select(root, ['native-v1', 'scoped', 'focused'], comparison);
}
for (const reference of ['file:unregistered', 'link:../outside', 'https://example.invalid/package.tgz']) {
  const root = fixture(), path = 'frontend/apps/native/package.json';
  const current = JSON.parse(readFileSync(join(harnessRoot, path), 'utf8'));
  const before = structuredClone(current); delete before.dependencies['expo-file-system'];
  write(root, path, JSON.stringify(before)); commit(root);
  const comparison = git(root, 'rev-parse', 'HEAD').toString().trim();
  current.dependencies['expo-file-system'] = reference;
  write(root, path, JSON.stringify(current));
  select(root, 'reject', comparison);
}
console.log(`Shared selection passed: ${count} snapshot/path/authority fixtures`);
JS
