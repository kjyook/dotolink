#!/usr/bin/env bash

SECRET_ROOT="$TMP_DIR/secret-root"
init_repo "$SECRET_ROOT"
mkdir -p "$SECRET_ROOT/scripts/harness" "$SECRET_ROOT/src"
cp "$ROOT_DIR/scripts/harness/check-secrets.sh" "$ROOT_DIR/scripts/harness/secret-scan.mjs" "$SECRET_ROOT/scripts/harness/"
printf '%s\n' clean >"$SECRET_ROOT/src/base.txt"
commit_all "$SECRET_ROOT" "secret scanner base"
SECRET_BASE="$(git -C "$SECRET_ROOT" rev-parse HEAD)"

run_secrets() {
  PINPOP_ROOT_DIR="$SECRET_ROOT" PINPOP_BASE_REF="$SECRET_BASE" bash "$SECRET_ROOT/scripts/harness/check-secrets.sh"
}

assert_latest_secret_result_redacted() {
  if grep -Fq "$synthetic_key" "$TMP_DIR/case-$passed.out"; then
    echo "not ok - secret scanner disclosed the matched value" >&2
    return 1
  fi
}

expect_pass "clean current candidate passes secret scan" run_secrets

synthetic_key="$(printf '%s%s' AKIA 0000000000000000)"
printf '%s\n' "$synthetic_key" >"$SECRET_ROOT/src/untracked.txt"
expect_fail "untracked credential-shaped content fails" "possible AWS access key" run_secrets

for injected_name in committed staged unstaged untracked; do
  write_nul "$TMP_DIR/injected-$injected_name.nul"
done
run_secrets_with_injected_datasets() {
  PINPOP_COMMITTED_DATASET="$TMP_DIR/injected-committed.nul" \
  PINPOP_STAGED_DATASET="$TMP_DIR/injected-staged.nul" \
  PINPOP_UNSTAGED_DATASET="$TMP_DIR/injected-unstaged.nul" \
  PINPOP_UNTRACKED_DATASET="$TMP_DIR/injected-untracked.nul" \
    run_secrets
}
expect_fail "standalone secret scan ignores injected empty membership datasets" \
  "possible AWS access key" run_secrets_with_injected_datasets
rm "$SECRET_ROOT/src/untracked.txt"

printf '%s\n' clean >"$SECRET_ROOT/src/bom-current.txt"
commit_all "$SECRET_ROOT" "establish clean current BOM mirror"
SECRET_CURRENT_BOM_PATH=$'\357\273\277src/bom-current.txt'
mkdir -p "$SECRET_ROOT/${SECRET_CURRENT_BOM_PATH%/*}"
printf '%s\n' "$synthetic_key" >"$SECRET_ROOT/$SECRET_CURRENT_BOM_PATH"
expect_fail "leading-BOM current path cannot alias a clean non-BOM mirror" \
  "possible AWS access key" run_secrets
assert_latest_secret_result_redacted
rm "$SECRET_ROOT/$SECRET_CURRENT_BOM_PATH"
git -C "$SECRET_ROOT" reset --hard -q "$SECRET_BASE"

printf '%s\n' "$synthetic_key" >"$SECRET_ROOT/src/staged.txt"
git -C "$SECRET_ROOT" add src/staged.txt
expect_fail "staged credential-shaped content fails" "possible AWS access key" run_secrets
git -C "$SECRET_ROOT" reset -q
rm "$SECRET_ROOT/src/staged.txt"

printf '%s\n' "$synthetic_key" >"$SECRET_ROOT/src/transient.txt"
commit_all "$SECRET_ROOT" "introduce transient credential"
rm "$SECRET_ROOT/src/transient.txt"
commit_all "$SECRET_ROOT" "remove transient credential"
expect_fail "secret added then removed before HEAD remains detectable" "possible AWS access key" run_secrets

SECRET_TRANSIENT_COMMIT="$(git -C "$SECRET_ROOT" rev-parse HEAD^1)"
SECRET_CLEAN_TREE="$(git -C "$SECRET_ROOT" rev-parse "$SECRET_BASE^{tree}")"
SECRET_REPLACEMENT_COMMIT="$(printf '%s\n' 'synthetic clean replacement' \
  | git -C "$SECRET_ROOT" commit-tree "$SECRET_CLEAN_TREE" -p "$SECRET_BASE")"
git -C "$SECRET_ROOT" replace "$SECRET_TRANSIENT_COMMIT" "$SECRET_REPLACEMENT_COMMIT"
expect_fail "Git replacement objects cannot hide a transient credential" \
  "possible AWS access key" run_secrets
git -C "$SECRET_ROOT" replace -d "$SECRET_TRANSIENT_COMMIT" >/dev/null

git -C "$SECRET_ROOT" reset --hard -q "$SECRET_BASE"
printf '%s\n' clean >"$SECRET_ROOT/src/bom-history.txt"
commit_all "$SECRET_ROOT" "establish clean history BOM mirror"
SECRET_HISTORY_BOM_PATH=$'\357\273\277src/bom-history.txt'
mkdir -p "$SECRET_ROOT/${SECRET_HISTORY_BOM_PATH%/*}"
printf '%s\n' "$synthetic_key" >"$SECRET_ROOT/$SECRET_HISTORY_BOM_PATH"
commit_all "$SECRET_ROOT" "introduce transient leading-BOM credential"
rm "$SECRET_ROOT/$SECRET_HISTORY_BOM_PATH"
commit_all "$SECRET_ROOT" "remove transient leading-BOM credential"
expect_fail "leading-BOM transient history path cannot alias a clean non-BOM mirror" \
  "possible AWS access key" run_secrets
assert_latest_secret_result_redacted

git -C "$SECRET_ROOT" reset --hard -q "$SECRET_BASE"
ln -s base.txt "$SECRET_ROOT/src/type-change.txt"
commit_all "$SECRET_ROOT" "add clean symlink"
rm "$SECRET_ROOT/src/type-change.txt"
printf '%s\n' "$synthetic_key" >"$SECRET_ROOT/src/type-change.txt"
commit_all "$SECRET_ROOT" "replace symlink with transient credential blob"
rm "$SECRET_ROOT/src/type-change.txt"
ln -s base.txt "$SECRET_ROOT/src/type-change.txt"
commit_all "$SECRET_ROOT" "restore clean symlink"
expect_fail "secret in a transient type-change blob remains detectable" \
  "possible AWS access key" run_secrets

git -C "$SECRET_ROOT" reset --hard -q "$SECRET_BASE"
node - "$SECRET_ROOT" "$SECRET_BASE" "$synthetic_key" <<'JS'
const { spawnSync } = require('child_process');
const [root, base, key] = process.argv.slice(2);
function git(args, input = undefined, encoding = 'utf8') {
  const result = spawnSync('git', args, { cwd: root, input, encoding });
  if (result.status !== 0) {
    process.stderr.write(result.stderr || 'git plumbing failed\n');
    process.exit(1);
  }
  return result.stdout;
}
const blob = git(['hash-object', '-w', '--stdin'], `${key}\n`).trim();
const baseSrc = git(['ls-tree', '-z', `${base}:src`], undefined, null);
const invalidEntry = Buffer.concat([
  Buffer.from(`100644 blob ${blob}\t`),
  Buffer.from('history-'), Buffer.from([0xff]), Buffer.from('.txt\0'),
]);
const srcTree = git(['mktree', '-z'], Buffer.concat([baseSrc, invalidEntry])).trim();
const rootRecords = git(['ls-tree', '-z', base], undefined, null)
  .subarray(0, -1).toString('binary').split('\0').map((record) => Buffer.from(record, 'binary'));
const rootInput = Buffer.concat(rootRecords.flatMap((record) => {
  const tab = record.indexOf(9);
  const name = record.subarray(tab + 1).toString('utf8');
  const value = name === 'src' ? Buffer.from(`040000 tree ${srcTree}\tsrc`) : record;
  return [value, Buffer.from([0])];
}));
const transientTree = git(['mktree', '-z'], rootInput).trim();
const transient = git(['commit-tree', transientTree, '-p', base], 'add invalid-byte transient path\n').trim();
const baseTree = git(['rev-parse', `${base}^{tree}`]).trim();
const restored = git(['commit-tree', baseTree, '-p', transient], 'remove invalid-byte transient path\n').trim();
git(['update-ref', 'HEAD', restored]);
JS
expect_fail "invalid-UTF-8 transient history path fails closed" \
  "path stream is not valid UTF-8" run_secrets

git -C "$SECRET_ROOT" reset --hard -q "$SECRET_BASE"
printf '\000%s\000' "$synthetic_key" >"$SECRET_ROOT/src/binary.bin"
expect_pass "binary content is not treated as a text secret source" run_secrets

run_large_secret_regression() {
  local fixture="$TMP_DIR/large-secret"
  init_repo "$fixture"
  node --input-type=module - "$ROOT_DIR" "$fixture" "$TMP_DIR" <<'JS'
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdirSync, writeFileSync, rmSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { join } from 'node:path';
const [source, root, temp] = process.argv.slice(2);
function git(args) {
  const r = spawnSync('git', args, { cwd: root, maxBuffer: 128 * 1024 * 1024 });
  assert.equal(r.status, 0, 'fixture Git command failed');
  assert.equal(r.error, undefined);
  return r.stdout;
}
const text = (b) => b.toString('utf8').trim();
const hash = (b) => createHash('sha256').update(b).digest('hex');
const key = 'AKIA' + '0'.repeat(16);
writeFileSync(join(root, 'base'), 'clean\n');
writeFileSync(join(root, 'place[1].txt'), 'clean\n');
writeFileSync(join(root, 'place1.txt'), 'clean\n');
git(['add', '.']); git(['commit', '-qm', 'secret fixture base']);
const base = text(git(['rev-parse', 'HEAD']));
const datasets = ['committed', 'staged', 'unstaged', 'untracked'].map((name) => join(temp, `large-secret-${name}.nul`));
function scan(membership = {}, env = process.env) {
  for (const [i, name] of ['committed', 'staged', 'unstaged', 'untracked'].entries()) {
    const paths = membership[name] ?? [];
    writeFileSync(datasets[i], paths.length ? paths.join('\0') + '\0' : '');
  }
  return spawnSync(process.execPath, [join(source, 'scripts/harness/secret-scan.mjs'), root, base, ...datasets], {
    env: { ...env, GIT_NO_REPLACE_OBJECTS: '1' }, encoding: 'utf8',
  });
}
function fails(result, reason) {
  assert.equal(result.status, 1, reason);
  assert.ok(!`${result.stdout}${result.stderr}`.includes(key), `${reason}: output must be redacted`);
  assert.ok(!result.stdout.includes('secret check passed'), reason);
}
const binary = Buffer.alloc(2 * 1024 * 1024, 97);
binary[0] = 0;
binary.write(key, binary.length - key.length);
writeFileSync(join(root, 'large.bin'), binary);
git(['add', 'large.bin']);
assert.equal(hash(git(['show', ':large.bin'])), hash(binary));
assert.equal(scan({ staged: ['large.bin'] }).status, 0, 'large staged NUL binary');
git(['commit', '-qm', 'large binary']);
assert.equal(hash(git(['show', 'HEAD:large.bin'])), hash(binary));
assert.equal(scan({ committed: ['large.bin'] }).status, 0, 'large committed NUL binary and history');
const largeText = 'a'.repeat(2 * 1024 * 1024) + '\n' + key + '\n';
writeFileSync(join(root, 'large.txt'), largeText);
git(['add', 'large.txt']);
fails(scan({ staged: ['large.txt'] }), 'secret after 1 MiB in staged text');
git(['commit', '-qm', 'transient large secret']);
fails(scan({ committed: ['large.txt'] }), 'secret after 1 MiB in committed text');
git(['rm', '-q', 'large.txt']); git(['commit', '-qm', 'remove large secret']);
fails(scan(), 'deleted intermediate large secret remains detected');
git(['reset', '--hard', '-q', base]);
git(['--literal-pathspecs', 'rm', '-q', 'place[1].txt']);
assert.ok(git(['show', ':place1.txt']), 'literal deletion preserves the similarly named file');
assert.equal(scan({ staged: ['place[1].txt'] }).status, 0, 'verified index deletion uses literal paths');
git(['commit', '-qm', 'literal deletion']);
assert.equal(scan({ committed: ['place[1].txt'] }).status, 0, 'verified HEAD deletion uses literal paths');
writeFileSync(join(root, 'existing.txt'), 'clean\n');
git(['add', 'existing.txt']); git(['commit', '-qm', 'existing candidate']);

const bin = join(temp, 'secret-fault-bin');
mkdirSync(bin);
const realGit = text(spawnSync('which', ['git'], { encoding: 'utf8' }).stdout);
writeFileSync(join(bin, 'git'), `#!${process.execPath}\n` + `
const fs = require('node:fs');
const cp = require('node:child_process');
const args = process.argv.slice(2);
const listing = args[0] === '--literal-pathspecs';
const blob = args[0] === 'cat-file' && args[1] === 'blob';
const target = process.env.FIXTURE_TARGET;
const hit = target === 'listing' ? listing : blob && (target === 'any' || args[2] === target);
if (hit) {
  process.stderr.write(${JSON.stringify(key)});
  if (process.env.FIXTURE_FAULT === 'signal') process.kill(process.pid, 'SIGTERM');
  else if (process.env.FIXTURE_FAULT === 'overflow') {
    const chunk = Buffer.alloc(1024 * 1024, 97);
    for (let i = 0; i < 66; i++) fs.writeSync(1, chunk);
  } else process.exit(Number(process.env.FIXTURE_FAULT));
} else {
  const r = cp.spawnSync(${JSON.stringify(realGit)}, args, { stdio: 'inherit' });
  process.exit(r.status ?? 1);
}
`, { mode: 0o755 });
const faultEnv = (fault, target) => ({ ...process.env, PATH: `${bin}:${process.env.PATH}`, FIXTURE_FAULT: fault, FIXTURE_TARGET: target });
for (const [fault, target, membership] of [
  ['128', 'HEAD:existing.txt', { committed: ['existing.txt'] }],
  ['128', ':existing.txt', { staged: ['existing.txt'] }],
  ['128', 'listing', { committed: ['place[1].txt'] }],
  ['128', 'listing', { staged: ['place[1].txt'] }],
  ['128', 'any', {}],
  ['7', 'any', { committed: ['existing.txt'] }],
  ['signal', 'any', { staged: ['existing.txt'] }],
  ['overflow', 'any', { committed: ['existing.txt'] }],
]) fails(scan(membership, faultEnv(fault, target)), `Git read ${fault} / ${target}`);
fails(scan({ committed: ['existing.txt'] }, { ...process.env, PATH: join(temp, 'no-git') }), 'Git spawn failure');
rmSync(join(root, 'existing.txt'));
assert.equal(scan({ unstaged: ['existing.txt'] }).status, 0, 'normal worktree deletion remains supported');
JS
}
expect_pass "large blobs and tail secrets are scanned completely; verified deletions differ from read failures" \
  run_large_secret_regression

run_secret_path_transition_regression() {
  local fixture="$TMP_DIR/secret-path-transitions"
  init_repo "$fixture"
  node --input-type=module - "$ROOT_DIR" "$fixture" "$TMP_DIR" <<'JS'
import assert from 'node:assert/strict';
import { mkdirSync, writeFileSync, readFileSync, rmSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { join } from 'node:path';
const [source, root, temp] = process.argv.slice(2);
const secret = true;
const realGit = spawnSync('which', ['git'], { encoding: 'utf8' }).stdout.trim();
function git(args) {
  const result = spawnSync(realGit, args, { cwd: root, encoding: 'utf8' });
  assert.equal(result.status, 0, 'fixture Git command');
  return result.stdout.trim();
}
const name = 'entry[1].json';
const child = `${name}/child.json`;
const sentinel = secret ? 'AKIA' + '0'.repeat(16) : 'EDGE_CONTENT_DO_NOT_PRINT';
const invalid = secret ? JSON.stringify({ value: sentinel }) : `{"${sentinel}":}`;
writeFileSync(join(root, name), '{}\n');
writeFileSync(join(root, 'entry1.json'), '{}\n');
writeFileSync(join(root, `${name}x`), '{}\n');
git(['add', '.']); git(['commit', '-qm', 'exact path fixture']);
const base = git(['rev-parse', 'HEAD']);
const states = ['committed', 'staged', 'unstaged', 'untracked'];
const datasets = states.map(state => join(temp, `secret-edge-${state}.nul`));
function scan(state, paths, env = process.env) {
  states.forEach((value, i) => writeFileSync(datasets[i], value === state ? paths.join('\0') + '\0' : ''));
  // These checks isolate current snapshots; the existing large-secret fixture covers history.
  const args = secret
    ? [join(source, 'scripts/harness/secret-scan.mjs'), root, git(['rev-parse', 'HEAD']), ...datasets]
    : [join(source, 'scripts/harness/validate-current-content.mjs'), ...datasets, root];
  return spawnSync(process.execPath, args, { env, encoding: 'utf8' });
}
function passes(result, label) { assert.equal(result.status, 0, label); }
function fails(result, label, diagnostic) {
  assert.equal(result.status, 1, label);
  assert.ok(!`${result.stdout}${result.stderr}`.includes(sentinel), `${label}: redaction`);
  if (diagnostic && !secret) assert.ok(result.stderr.includes(diagnostic), `${label}: safe diagnostic`);
}
function save(state) {
  git(['add', '-A']);
  if (state === 'committed') git(['commit', '-qm', 'path transition snapshot']);
}
const bin = join(temp, 'secret-presence-bin');
mkdirSync(bin);
const log = join(temp, 'secret-presence-argv.jsonl');
writeFileSync(join(bin, 'git'), `#!${process.execPath}\n` + `
const fs = require('node:fs');
const cp = require('node:child_process');
const args = process.argv.slice(2);
fs.appendFileSync(${JSON.stringify(log)}, JSON.stringify(args) + '\\n');
const mode = process.env.FIXTURE_PRESENCE;
if (args[0] === '--literal-pathspecs' && mode !== 'real') {
  process.stderr.write(${JSON.stringify(sentinel)});
  if (mode === 'unterminated') process.stdout.write('entry[1].json');
  else if (mode === 'empty-record') process.stdout.write('entry[1].json\\0\\0');
  else if (mode === 'utf8') process.stdout.write(Buffer.from([0xff, 0]));
  else if (mode === 'exact-tree') process.stdout.write('tree.json\\0');
  else if (mode === 'partial-nonzero') { process.stdout.write('entry[1].json\\0'); process.exit(7); }
  else if (mode === 'signal') process.kill(process.pid, 'SIGTERM');
  else process.exit(7);
} else {
  const result = cp.spawnSync(${JSON.stringify(realGit)}, args, { stdio: 'inherit' });
  process.exit(result.status ?? 1);
}
`, { mode: 0o755 });
const env = mode => ({ ...process.env, PATH: `${bin}:${process.env.PATH}`, FIXTURE_PRESENCE: mode });
for (const state of ['staged', 'committed']) {
  git(['reset', '--hard', '-q', base]);
  rmSync(join(root, name)); mkdirSync(join(root, name));
  writeFileSync(join(root, child), '{}\n'); save(state);
  writeFileSync(log, '');
  passes(scan(state, [name], env('real')), `${state}: file replaced by directory`);
  const calls = readFileSync(log, 'utf8').trim().split('\n').map(line => JSON.parse(line));
  assert.ok(!calls.some(args => args[0] === 'show' || args[0] === 'cat-file'), 'absent exact path is never read as a tree');
  passes(scan(state, [child]), `${state}: descendant is independently readable`);
  writeFileSync(join(root, child), invalid); save(state);
  fails(scan(state, [child]), `${state}: descendant content still inspected`);
  rmSync(join(root, name), { recursive: true });
  writeFileSync(join(root, name), '{}\n'); save(state);
  passes(scan(state, [name, child]), `${state}: directory replaced by file with deleted descendant`);
  writeFileSync(join(root, name), invalid); save(state);
  fails(scan(state, [name]), `${state}: exact file content still inspected`);

  git(['reset', '--hard', '-q', base]);
  for (const mode of ['unterminated', 'empty-record', 'utf8', 'partial-nonzero', 'signal']) {
    writeFileSync(log, '');
    const diagnostic = mode === 'signal' ? '(signal)' : mode === 'partial-nonzero' ? '(nonzero exit)' : '(invalid presence stream)';
    fails(scan(state, [name], env(mode)), `${state}: ${mode} presence rejected`, diagnostic);
    const calls = readFileSync(log, 'utf8').trim().split('\n').map(line => JSON.parse(line));
    assert.equal(calls.length, 1, 'failed presence stops before any blob read');
  }

  mkdirSync(join(root, 'tree.json')); writeFileSync(join(root, 'tree.json/child.txt'), 'clean\n');
  save(state);
  fails(scan(state, ['tree.json'], env('exact-tree')), `${state}: a tree cannot be consumed as blob`, '(nonzero exit)');
  git(['reset', '--hard', '-q', base]);
  git(['update-index', '--add', '--cacheinfo', `160000,${base},module.json`]);
  if (state === 'committed') git(['commit', '-qm', 'gitlink fixture']);
  fails(scan(state, ['module.json']), `${state}: a commit cannot be consumed as blob`, '(nonzero exit)');
}
JS
}
expect_pass "HEAD/index exact paths handle both file-directory transitions and reject invalid presence or non-blob objects" \
  run_secret_path_transition_regression
