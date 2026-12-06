#!/usr/bin/env bash

CONTENT_CHECK="$ROOT_DIR/scripts/harness/validate-current-content.mjs"
CONTENT_ROOT="$TMP_DIR/current-content-root"
init_repo "$CONTENT_ROOT"
mkdir -p "$CONTENT_ROOT/src"
printf '%s\n' 'const base = true;' >"$CONTENT_ROOT/src/base.js"
commit_all "$CONTENT_ROOT" "base"

empty="$TMP_DIR/content-empty.nul"
write_nul "$empty"

run_content() {
  local committed="$1" staged="$2" unstaged="$3" untracked="$4"
  PINPOP_ROOT_DIR="$CONTENT_ROOT" node "$CONTENT_CHECK" "$committed" "$staged" "$unstaged" "$untracked" "$CONTENT_ROOT"
}

write_nul "$TMP_DIR/content-committed.nul" src/base.js
expect_pass "committed clean text is checked from HEAD" run_content "$TMP_DIR/content-committed.nul" "$empty" "$empty" "$empty"

printf '%s\n' 'const committed = true; ' >"$CONTENT_ROOT/src/committed.js"
commit_all "$CONTENT_ROOT" "bad committed whitespace"
write_nul "$TMP_DIR/content-bad-committed.nul" src/committed.js
expect_fail "committed trailing whitespace fails with a clean worktree" "trailing whitespace" \
  run_content "$TMP_DIR/content-bad-committed.nul" "$empty" "$empty" "$empty"

printf '%s\n' '{ bad json' >"$CONTENT_ROOT/src/staged.json"
git -C "$CONTENT_ROOT" add src/staged.json
printf '%s\n' '{"fixed":true}' >"$CONTENT_ROOT/src/staged.json"
write_nul "$TMP_DIR/content-staged.nul" src/staged.json
write_nul "$TMP_DIR/content-unstaged.nul" src/staged.json
expect_fail "staged JSON is checked independently from its worktree version" "staged index" \
  run_content "$empty" "$TMP_DIR/content-staged.nul" "$TMP_DIR/content-unstaged.nul" "$empty"

printf '%s\n' 'if then' >"$CONTENT_ROOT/src/bad.sh"
write_nul "$TMP_DIR/content-bad-shell.nul" src/bad.sh
expect_fail "unstaged shell syntax is checked" "shell syntax failed" \
  run_content "$empty" "$empty" "$TMP_DIR/content-bad-shell.nul" "$empty"

printf '%s\n' 'echo LEAK_SENTINEL_DO_NOT_PRINT )' >"$CONTENT_ROOT/src/redacted.sh"
write_nul "$TMP_DIR/content-redacted-shell.nul" src/redacted.sh
redacted_output="$TMP_DIR/content-redacted-shell.out"
redacted_status=0
run_content "$empty" "$empty" "$empty" "$TMP_DIR/content-redacted-shell.nul" \
  >"$redacted_output" 2>&1 || redacted_status=$?
if [ "$redacted_status" -ne 0 ] \
  && grep -Fq 'shell syntax failed' "$redacted_output" \
  && ! grep -Fq 'LEAK_SENTINEL_DO_NOT_PRINT' "$redacted_output"; then
  pass_case "shell parser diagnostics do not echo candidate content"
else
  echo "not ok - shell parser diagnostics do not echo candidate content" >&2
  sed -n '1,80p' "$redacted_output" >&2
  return 1
fi

printf '%s\n' '{"LEAK_JSON_SENTINEL_DO_NOT_PRINT": }' >"$CONTENT_ROOT/src/redacted.json"
write_nul "$TMP_DIR/content-redacted-json.nul" src/redacted.json
redacted_json_output="$TMP_DIR/content-redacted-json.out"
redacted_json_status=0
run_content "$empty" "$empty" "$empty" "$TMP_DIR/content-redacted-json.nul" \
  >"$redacted_json_output" 2>&1 || redacted_json_status=$?
if [ "$redacted_json_status" -ne 0 ] \
  && grep -Fq 'JSON parse failed' "$redacted_json_output" \
  && ! grep -Fq 'LEAK_JSON_SENTINEL_DO_NOT_PRINT' "$redacted_json_output"; then
  pass_case "JSON parser diagnostics do not echo candidate content"
else
  echo "not ok - JSON parser diagnostics do not echo candidate content" >&2
  sed -n '1,80p' "$redacted_json_output" >&2
  return 1
fi

printf '%s\n' 'untracked ' >"$CONTENT_ROOT/src/untracked.txt"
write_nul "$TMP_DIR/content-untracked.nul" src/untracked.txt
expect_fail "untracked trailing whitespace is checked" "untracked worktree" \
  run_content "$empty" "$empty" "$empty" "$TMP_DIR/content-untracked.nul"

write_nul "$TMP_DIR/content-deleted.nul" src/deleted.txt
expect_pass "deleted paths skip current-content parsing" run_content "$TMP_DIR/content-deleted.nul" "$empty" "$empty" "$empty"

printf '\000\001\002' >"$CONTENT_ROOT/src/binary.bin"
ln -s base.js "$CONTENT_ROOT/src/link"
write_nul "$TMP_DIR/content-binary.nul" src/binary.bin src/link
expect_pass "untracked binary and symlink are not text candidates" run_content "$empty" "$empty" "$empty" "$TMP_DIR/content-binary.nul"

newline_path=$'src/new\nline.sh'
printf '%s\n' 'printf ok' >"$CONTENT_ROOT/$newline_path"
write_nul "$TMP_DIR/content-newline.nul" "$newline_path"
expect_pass "NUL dataset preserves a newline-containing path" run_content "$empty" "$empty" "$empty" "$TMP_DIR/content-newline.nul"

run_large_content_regression() {
  local fixture="$TMP_DIR/large-content"
  init_repo "$fixture"
  node --input-type=module - "$ROOT_DIR" "$fixture" "$TMP_DIR" <<'JS'
import assert from 'node:assert/strict';
import { mkdirSync, writeFileSync, rmSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { join } from 'node:path';
const [source, root, temp] = process.argv.slice(2);
function git(args) {
  const r = spawnSync('git', args, { cwd: root, maxBuffer: 128 * 1024 * 1024 });
  assert.equal(r.status, 0, 'fixture Git command failed');
  assert.equal(r.error, undefined);
  return r.stdout.toString('utf8').trim();
}
const padding = 'a'.repeat(2 * 1024 * 1024);
const sentinel = 'CONTENT_VALUE_DO_NOT_PRINT';
const types = [
  ['json', JSON.stringify({ padding }), `{"padding":"${padding}","${sentinel}":}`],
  ['sh', `#${padding}\nprintf ok\n`, `#${padding}\necho ${sentinel} )\n`],
  ['txt', padding + '\n', padding + '\n' + sentinel + ' \n'],
];
const states = ['committed', 'staged', 'unstaged', 'untracked'];
for (const state of states.slice(0, 3)) for (const [ext] of types) writeFileSync(join(root, `${state}.${ext}`), ext === 'json' ? '{}\n' : '# clean\n');
for (const name of ['place[1].txt', 'place1.txt']) writeFileSync(join(root, name), 'clean\n');
git(['add', '.']); git(['commit', '-qm', 'content fixture base']);
const base = git(['rev-parse', 'HEAD']);
const datasets = states.map((state) => join(temp, `large-content-${state}.nul`));
function scan(membership = {}, env = process.env) {
  states.forEach((state, i) => {
    const paths = membership[state] ?? [];
    writeFileSync(datasets[i], paths.length ? paths.join('\0') + '\0' : '');
  });
  return spawnSync(process.execPath, [join(source, 'scripts/harness/validate-current-content.mjs'), ...datasets, root], {
    env, encoding: 'utf8',
  });
}
function fails(result, label, diagnostic) {
  assert.equal(result.status, 1, label);
  if (diagnostic) assert.ok(result.stderr.includes(diagnostic), `${label}: safe failure kind`);
  assert.ok(!`${result.stdout}${result.stderr}`.includes(sentinel), `${label}: redacted diagnostic`);
  assert.ok(!result.stdout.includes('current content checks passed'), label);
}
for (const state of states) {
  for (const [ext, valid, invalid] of types) {
    const name = `${state}.${ext}`;
    for (const [content, expected] of [[valid, 0], [invalid, 1]]) {
      git(['reset', '--hard', '-q', base]);
      writeFileSync(join(root, name), content);
      if (state === 'committed' || state === 'staged') git(['add', name]);
      if (state === 'committed') git(['commit', '-qm', 'large content snapshot']);
      // A valid worktree must not mask the invalid HEAD or staged representation.
      if (state === 'committed' || state === 'staged') writeFileSync(join(root, name), valid);
      const result = scan({ [state]: [name] });
      if (expected) fails(result, `${state} ${ext} tail error`);
      else assert.equal(result.status, 0, `${state} valid ${ext}`);
    }
    if (state === 'untracked') rmSync(join(root, name));
  }
  git(['reset', '--hard', '-q', base]);
  const name = `${state}-binary.json`;
  const binary = Buffer.alloc(2 * 1024 * 1024, 97);
  binary[0] = 0;
  writeFileSync(join(root, name), binary);
  if (state === 'committed' || state === 'staged') git(['add', name]);
  if (state === 'committed') git(['commit', '-qm', 'large NUL binary']);
  assert.equal(scan({ [state]: [name] }).status, 0, `${state} binary exclusion`);
  if (state === 'unstaged' || state === 'untracked') rmSync(join(root, name));
}
git(['reset', '--hard', '-q', base]);
git(['--literal-pathspecs', 'rm', '-q', 'place[1].txt']);
assert.ok(git(['show', ':place1.txt']), 'literal deletion preserves the similarly named file');
assert.equal(scan({ staged: ['place[1].txt'] }).status, 0, 'verified index literal deletion');
git(['commit', '-qm', 'verified HEAD deletion']);
assert.equal(scan({ committed: ['place[1].txt'] }).status, 0, 'verified HEAD literal deletion');
const bin = join(temp, 'content-fault-bin');
mkdirSync(bin);
const realGit = spawnSync('which', ['git'], { encoding: 'utf8' }).stdout.trim();
writeFileSync(join(bin, 'git'), `#!${process.execPath}\n` + `
const fs = require('node:fs');
const cp = require('node:child_process');
const args = process.argv.slice(2);
const target = process.env.FIXTURE_TARGET;
const blob = args[0] === 'cat-file' && args[1] === 'blob';
const hit = target === 'listing' ? args[0] === '--literal-pathspecs' : blob;
if (hit) {
  process.stderr.write(${JSON.stringify(sentinel)});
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
for (const state of ['committed', 'staged']) {
  for (const [fault, target, path] of [
    ['128', 'blob', 'place1.txt'], ['7', 'listing', 'place[1].txt'],
    ['7', 'blob', 'place1.txt'], ['signal', 'blob', 'place1.txt'],
  ]) fails(scan({ [state]: [path] }, { ...process.env, PATH: `${bin}:${process.env.PATH}`, FIXTURE_FAULT: fault, FIXTURE_TARGET: target }), `${state} ${fault} ${target}`, fault === 'signal' ? '(signal)' : '(nonzero exit)');
}
fails(scan({ committed: ['place1.txt'] }, { ...process.env, PATH: `${bin}:${process.env.PATH}`, FIXTURE_FAULT: 'overflow', FIXTURE_TARGET: 'blob' }), 'overflow never publishes partial content Pass', '(buffer overflow)');
fails(scan({ staged: ['place1.txt'] }, { ...process.env, PATH: join(temp, 'no-git') }), 'spawn failure', '(spawn error)');
JS
}
expect_pass "large content retains all four snapshots and rejects tail syntax, whitespace and Git read failures" \
  run_large_content_regression

run_content_path_transition_regression() {
  local fixture="$TMP_DIR/content-path-transitions"
  init_repo "$fixture"
  node --input-type=module - "$ROOT_DIR" "$fixture" "$TMP_DIR" <<'JS'
import assert from 'node:assert/strict';
import { mkdirSync, writeFileSync, readFileSync, rmSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { join } from 'node:path';
const [source, root, temp] = process.argv.slice(2);
const secret = false;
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
const datasets = states.map(state => join(temp, `content-edge-${state}.nul`));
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
const bin = join(temp, 'content-presence-bin');
mkdirSync(bin);
const log = join(temp, 'content-presence-argv.jsonl');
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
  run_content_path_transition_regression
