import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync, appendFileSync, readdirSync, cpSync, rmSync, realpathSync, chmodSync, symlinkSync, existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { createPolicyContext, groupInput, fixtureEnvironment, FIXTURE_ENVIRONMENT_ALLOWLIST, FIXTURE_ENVIRONMENT_FIXED } from '../policy-reuse.mjs';
import { RECOMMENDATION_V39_PATHS, MY_HOME_V38_PATHS, NAVER_REVIEW_V40_PATHS, NAVER_MINIMAL_V37_PATHS, NAVER_JOINT_V36_PATHS, SHARED_ENRICHMENT_V35_PATHS } from '../select-infra-checks.mjs';
import { POLICY_GROUPS } from '../select-policy-checks.mjs';
const source = dirname(dirname(fileURLToPath(import.meta.url)));
const temp = realpathSync(mkdtempSync(join(tmpdir(), 'pinpop-reuse-regression-')));
const root = join(temp, 'repo'), log = join(temp, 'executions'), control = join(temp, 'control');
// Runner fixtures receive only allowlisted variables, so sentinel controls and the
// execution log travel through absolute paths written into the synthetic scripts.
const controlFiles = { POLICY_TEST_FAIL: 'fail', POLICY_TEST_INTERRUPT: 'interrupt', POLICY_TEST_DRIFT: 'drift',
  POLICY_TEST_CONTROL: 'control', POLICY_TEST_GIT_INPUTS: 'git-inputs', POLICY_TEST_ABSENT: 'absent', POLICY_TEST_PRESENT: 'present' };
const env = { ...process.env };
for (const key of ['CI', 'GITHUB_ACTIONS', 'CODEBUILD_BUILD_ID', 'PINPOP_ROOT_DIR', 'PINPOP_BASE_REF']) delete env[key];
let checks = 0, serial = 0;
const manifest = JSON.stringify({ packageManager: JSON.parse(readFileSync(join(source, '../../package.json'))).packageManager, scripts: { 'fixture:policy': 'node scripts/harness/policy-reuse.mjs run', 'fixture:launchers': 'node scripts/harness/tests/launcher.mjs' } }) + '\n';
const git = (dir, ...args) => execFileSync('git', args, { cwd: dir, env, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
const put = (dir, path, value) => { mkdirSync(dirname(join(dir, path)), { recursive: true }); writeFileSync(join(dir, path), value); };
const commit = (dir, message) => { git(dir, 'add', '-A'); git(dir, '-c', 'core.hooksPath=/dev/null', '-c', 'commit.gpgsign=false', 'commit', '-qm', message); return git(dir, 'rev-parse', 'HEAD'); };
function fixture(dir) {
  mkdirSync(dir); git(dir, 'init', '-q', '-b', 'develop'); git(dir, 'config', 'user.name', 'Fixture'); git(dir, 'config', 'user.email', 'fixture@example.invalid');
  for (const file of ['select-infra-checks.mjs', 'workflow-scheduling-impact.mjs', 'policy-reuse.mjs', 'candidate-identity.mjs', 'select-policy-checks.mjs', 'select-shared-checks.mjs', 'test-policy.sh', 'tests/run.sh', 'tests/lib.sh']) put(dir, `scripts/harness/${file}`, readFileSync(join(source, file)));
  for (const group of POLICY_GROUPS) put(dir, `scripts/harness/tests/${group}.sh`, `
[ -z "\${REUSE_LEAK-}" ] || exit 71
if [ -n "\${POLICY_TEST_RAW_NODE+x}" ]; then
  [ "\${NODE-}" = "$POLICY_TEST_RAW_NODE" ] || exit 74
else
  [ -z "\${NODE+x}" ] || exit 74
fi
REUSE_LEAK=present
if declare -F policy_probe >/dev/null; then exit 78; fi
printf '%s:%s:%s\\n' '${group}' "$$" "$TMP_DIR" >>'${log}'
if [ "$(cat '${control}/fail' 2>/dev/null)" = '${group}' ]; then exit 17; fi
if [ "$(cat '${control}/interrupt' 2>/dev/null)" = '${group}' ]; then kill -TERM "$$"; fi
if [ "$(cat '${control}/drift' 2>/dev/null)" = '${group}' ]; then printf 'drift\\n' >>README.md; fi
if [ "$(cat '${control}/control' 2>/dev/null)" = '${group}' ]; then printf 'drift\\n' >>"$(cat '${control}/control-path')"; fi
if [ -e '${control}/absent' ]; then while IFS= read -r key; do [ -z "\${!key+x}" ] || exit 76; done <'${control}/absent'; fi
if [ -e '${control}/present' ]; then while IFS= read -r key; do [ -n "\${!key+x}" ] || exit 77; done <'${control}/present'; fi
if [ -e '${control}/git-inputs' ]; then
  git init -q "$TMP_DIR/empty-git"
  [ ! -e "$TMP_DIR/empty-git/.git/hooks/sentinel" ] || exit 72
  [ "$(git -C "$TMP_DIR/empty-git" check-attr fixture -- sample.txt)" = 'sample.txt: fixture: unspecified' ] || exit 73
  ignored=0; git -C "$TMP_DIR/empty-git" check-ignore -q ignored.txt || ignored=$?
  [ "$ignored" = 1 ] || exit 75
fi
passed=$((passed + 1))
`);
  // Both launchers inherit the same package-manager settings; only invocation metadata differs.
  put(dir, 'scripts/harness/tests/launcher.mjs', `
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
const context = process.argv[2];
const direct = spawnSync(process.execPath, ['scripts/harness/policy-reuse.mjs', 'run', context], { encoding: 'utf8' });
assert.equal(direct.status, 0, direct.stdout + direct.stderr);
process.stdout.write(direct.stdout);
const nested = spawnSync(process.execPath, [process.env.npm_execpath, 'run', 'fixture:policy', context], { encoding: 'utf8' });
assert.equal(nested.status, 0, nested.stdout + nested.stderr);
assert.match(nested.stdout, /executed=0; reused=12/);
process.stdout.write(nested.stdout);
`);
  put(dir, 'README.md', '# fixture\n'); put(dir, 'package.json', manifest); put(dir, '.github/workflows/harness-check.yml', '# fixture\n');
  put(dir, 'scripts/docker/compose-smoke-test.sh', readFileSync(join(source, '../docker/compose-smoke-test.sh')));
  chmodSync(join(dir, 'scripts/docker/compose-smoke-test.sh'), 0o755);
  put(dir, 'docker-compose.dev.yml', readFileSync(join(source, '../../docker-compose.dev.yml')));
  commit(dir, 'initial');
}
function run(dir, groups = [...POLICY_GROUPS], extra = {}, reuse = true, alter = null, launcher = 'node') {
  const output = join(temp, `context-${serial++}`); mkdirSync(output);
  const identity = join(output, 'identity'), plan = join(output, 'plan.json'), context = join(output, 'context.json');
  const head = git(dir, 'rev-parse', 'HEAD'), refs = [head, head, head, '-'];
  execFileSync(process.execPath, [join(dir, 'scripts/harness/candidate-identity.mjs'), identity, ...refs], { cwd: dir, env });
  writeFileSync(plan, JSON.stringify({ policy: { kind: groups.length === POLICY_GROUPS.length ? 'full' : 'groups', groups }, policyReuse: reuse }));
  createPolicyContext(context, dir, plan, identity, refs, []);
  if (alter) alter({ plan, context });
  const command = launcher === 'pnpm' ? ['pnpm', '--config.verify-deps-before-run=false', 'run', 'fixture:launchers', context]
    : [process.execPath, join(dir, 'scripts/harness/policy-reuse.mjs'), 'run', context];
  const environment = { ...env };
  rmSync(control, { recursive: true, force: true }); mkdirSync(control);
  for (const [key, value] of Object.entries(extra)) {
    if (controlFiles[key]) writeFileSync(join(control, controlFiles[key]), value); else environment[key] = value;
  }
  if (extra.POLICY_TEST_CONTROL) writeFileSync(join(control, 'control-path'), plan);
  try {
    const result = spawnSync(command[0], command.slice(1), { cwd: dir, env: environment, encoding: 'utf8', maxBuffer: 8 * 1024 * 1024 });
    return { ...result, text: result.stdout + result.stderr };
  } finally { rmSync(control, { recursive: true, force: true }); }
}
function counts(result, executed, reused) { assert.equal(result.status, 0, result.text); assert.match(result.text, new RegExp(`executed=${executed}; reused=${reused}`)); checks++; }
const cache = (dir) => join(realpathSync(join(dir, git(dir, 'rev-parse', '--git-common-dir'))), 'pinpop-policy-results/v1');
const records = (dir) => { try { return readdirSync(cache(dir), { recursive: true }).filter((path) => path.endsWith('.json')); } catch { return []; } };
try {
  fixture(root);
  counts(run(root), 12, 0);
  const coldRows = readFileSync(log, 'utf8').trim().split('\n');
  assert.equal(new Set(coldRows.map((line) => line.split(':')[1])).size, 12);
  assert.equal(new Set(coldRows.map((line) => line.split(':')[2])).size, 12); checks++;
  counts(run(root), 0, 12);
  counts(run(root, [...POLICY_GROUPS], { NODE: '/unused/launcher/node' }), 0, 12);
  counts(run(root, [...POLICY_GROUPS], {}, true, null, 'pnpm'), 0, 12);
  // The approved closed allowlist and runner-fixed values (spec R1).
  assert.deepEqual([...FIXTURE_ENVIRONMENT_ALLOWLIST], ['PATH', 'HOME', 'USER', 'LOGNAME', 'TMPDIR', 'TZ',
    'LANG', 'LANGUAGE', 'LC_ALL', 'LC_ADDRESS', 'LC_COLLATE', 'LC_CTYPE', 'LC_IDENTIFICATION', 'LC_MEASUREMENT',
    'LC_MESSAGES', 'LC_MONETARY', 'LC_NAME', 'LC_NUMERIC', 'LC_PAPER', 'LC_TELEPHONE', 'LC_TIME',
    'CI', 'GITHUB_ACTIONS', 'CODEBUILD_BUILD_ID', 'DOCKER_HOST', 'DOCKER_CONTEXT', 'DOCKER_CONFIG', 'DOCKER_CERT_PATH', 'DOCKER_TLS_VERIFY']);
  assert.deepEqual({ ...FIXTURE_ENVIRONMENT_FIXED }, { GIT_NO_REPLACE_OBJECTS: '1', GIT_CONFIG_NOSYSTEM: '1', GIT_CONFIG_GLOBAL: '/dev/null',
    GIT_TEMPLATE_DIR: '', GIT_ATTR_NOSYSTEM: '1', GIT_CONFIG_COUNT: '2', GIT_CONFIG_KEY_0: 'core.attributesFile', GIT_CONFIG_VALUE_0: '/dev/null',
    GIT_CONFIG_KEY_1: 'core.excludesFile', GIT_CONFIG_VALUE_1: '/dev/null' });
  assert.ok(Object.isFrozen(FIXTURE_ENVIRONMENT_ALLOWLIST) && Object.isFrozen(FIXTURE_ENVIRONMENT_FIXED)); checks++;
  // Session/window ids, sockets, launcher metadata, internal names and formerly rejected hooks.
  const outside = { CLAUDE_CODE_SESSION_ID: 'session-b', ORCA_TAB_ID: 'tab-b', LC_TERMINAL: 'policy-terminal',
    SSH_AUTH_SOCK: join(temp, 'agent.sock'), PINPOP_POLICY_TEST_INTERNAL: 'internal', npm_config_policy_test: '1', NODE: '/unused/node',
    BASH_ENV: '/dev/null', ENV: '/dev/null', 'BASH_FUNC_policy_probe%%': '() { exit 78; }', NODE_OPTIONS: '--no-warnings',
    LD_POLICY_TEST: '1', DYLD_POLICY_TEST: '1', GIT_EXEC_PATH: '/unregistered/git-helpers', GIT_CONFIG_COUNT: '1',
    GIT_CONFIG_KEY_0: 'core.hooksPath', GIT_CONFIG_VALUE_0: join(temp, 'hooks'), XDG_CONFIG_HOME: join(temp, 'xdg'),
    GIT_TEMPLATE_DIR: join(temp, 'templates') };
  const allowed = { PATH: '/fixture/bin', HOME: '/fixture/home', TZ: 'UTC', LC_CTYPE: 'C', CI: 'false', DOCKER_HOST: 'unix:///fixture/docker.sock' };
  assert.deepEqual(fixtureEnvironment('/fixture/root', { ...outside, ...allowed, PINPOP_ROOT_DIR: '/caller/root' }),
    { ...allowed, ...FIXTURE_ENVIRONMENT_FIXED, PINPOP_ROOT_DIR: '/fixture/root' }); checks++;
  counts(run(root, [...POLICY_GROUPS], outside), 0, 12);
  // Controls are files, not inputs; an allowlisted value forces both groups to execute.
  const partialFailure = run(root, ['classifier', 'backend-selection'], { TZ: 'Etc/GMT-5', POLICY_TEST_FAIL: 'backend-selection' });
  assert.notEqual(partialFailure.status, 0); assert.match(partialFailure.text, /policy classifier: executed Pass/);
  assert.match(partialFailure.text, /backend-selection failed/);
  counts(run(root, ['classifier'], { TZ: 'Etc/GMT-5', POLICY_TEST_FAIL: 'backend-selection' }), 0, 1);
  put(root, 'docs/specs/features/demo/work-items/work.md', 'Status: Implemented\nVerification result: Pass\n'); commit(root, 'verifier evidence');
  counts(run(root), 0, 12);
  put(root, 'docs/specs/features/demo/work-items/work.md', 'Status: Implemented\nVerification result: Pass\nReview result: Pass\n'); commit(root, 'reviewer evidence');
  counts(run(root, ['classifier', 'dispatcher']), 0, 2);
  const worktree = join(temp, 'closure-worktree'); git(root, 'worktree', 'add', '-q', '-b', 'closure', worktree);
  counts(run(worktree), 0, 12);
  // Raw Markdown is an input if it is in a registered runtime subtree.
  put(root, 'scripts/harness/fixture.md', 'raw fixture\n'); counts(run(root, ['classifier']), 1, 0);
  appendFileSync(join(root, 'scripts/harness/fixture.md'), 'changed\n'); counts(run(root, ['classifier']), 1, 0);
  rmSync(join(root, 'scripts/harness/fixture.md')); counts(run(root, ['classifier']), 0, 1);
  const original = readFileSync(join(root, 'scripts/harness/tests/classifier.sh'));
  appendFileSync(join(root, 'scripts/harness/tests/classifier.sh'), '# input change\n');
  counts(run(root, ['classifier', 'dispatcher']), 1, 1);
  writeFileSync(join(root, 'scripts/harness/tests/classifier.sh'), original);
  // An allowlisted value is an input; an unlisted one is not.
  counts(run(root, ['classifier'], { TZ: 'Etc/GMT-3' }), 1, 0);
  counts(run(root, ['classifier'], { TZ: 'Etc/GMT-3', POLICY_TEST_VALUE: 'different' }), 0, 1);
  const before = groupInput(root, 'dispatcher', {});
  put(root, 'package.json', '{"changed":true}\n'); assert.notEqual(groupInput(root, 'dispatcher', {}), before); checks++;
  counts(run(root, ['dispatcher']), 1, 0); put(root, 'package.json', manifest);
  const helperPath = 'scripts/docker/compose-smoke-test.sh';
  const helperBytes = readFileSync(join(root, helperPath));
  for (const group of ['spec-selection', 'dispatcher']) {
    const initial = groupInput(root, group, {});
    appendFileSync(join(root, helperPath), '# helper byte change\n');
    const changed = groupInput(root, group, {}); assert.notEqual(changed, initial, `${group} helper bytes`);
    chmodSync(join(root, helperPath), 0o644);
    const modeChanged = groupInput(root, group, {}); assert.notEqual(modeChanged, changed, `${group} helper mode`);
    rmSync(join(root, helperPath)); assert.notEqual(groupInput(root, group, {}), modeChanged, `${group} helper presence`);
    put(root, helperPath, helperBytes); chmodSync(join(root, helperPath), 0o755);
    checks++;
  }
  // These two fixtures actually copy root Compose bytes. Separate runtime
  // config/smoke files and runbook bodies are not policy result consumers.
  const composePath = 'docker-compose.dev.yml', composeBytes = readFileSync(join(root, composePath));
  for (const group of ['spec-selection', 'dispatcher']) {
    const initial = groupInput(root, group, {});
    appendFileSync(join(root, composePath), '# compose byte change\n');
    const bytes = groupInput(root, group, {}); assert.notEqual(bytes, initial);
    chmodSync(join(root, composePath), 0o755);
    const mode = groupInput(root, group, {}); assert.notEqual(mode, bytes);
    rmSync(join(root, composePath)); assert.notEqual(groupInput(root, group, {}), mode);
    symlinkSync(join(root, 'README.md'), join(root, composePath));
    assert.throws(() => groupInput(root, group, {}), /unregistered input type/);
    rmSync(join(root, composePath)); put(root, composePath, composeBytes); chmodSync(join(root, composePath), 0o644);
    assert.equal(groupInput(root, group, {}), initial);
    for (const path of ['infra/local-observability/config.alloy', 'scripts/infra/local-observability/smoke.mjs', 'docs/runbooks/local-loki-observability.md']) put(root,path,'synthetic non-consumed input\n');
    assert.equal(groupInput(root, group, {}), initial); checks++;
  }
  // V34 and historical guard bytes are now executed by the source-oracle matrix.
  for (const group of ['spec-selection', 'dispatcher']) for (const path of [...RECOMMENDATION_V39_PATHS, ...MY_HOME_V38_PATHS, ...NAVER_REVIEW_V40_PATHS, ...NAVER_MINIMAL_V37_PATHS, ...NAVER_JOINT_V36_PATHS,...SHARED_ENRICHMENT_V35_PATHS,
    'infra/postgresql/sql/V34__create_announcements_and_support.sql',
    'infra/postgresql/tests/announcements-support-v34.sh',
    'infra/postgresql/tests/announcements-support-v34-catalog.sql',
    'infra/postgresql/tests/source-context-cache-flights-v24.sh',
    'infra/postgresql/tests/neutral-place-enrichment-v31.sh',
    'infra/postgresql/tests/naver-service-policy-v32.sh',
  ]) {
    const prior=existsSync(join(root,path))?readFileSync(join(root,path)):null;
    put(root,path,'V34 oracle input\n'); const initial=groupInput(root,group,{});
    appendFileSync(join(root,path),'changed bytes\n'); const changed=groupInput(root,group,{});assert.notEqual(changed,initial);
    chmodSync(join(root,path),0o755);const mode=groupInput(root,group,{});assert.notEqual(mode,changed);
    rmSync(join(root,path));assert.notEqual(groupInput(root,group,{}),mode);
    symlinkSync(join(root,'README.md'),join(root,path));assert.throws(()=>groupInput(root,group,{}),/unregistered input type/);
    rmSync(join(root,path));if(prior!==null)put(root,path,prior);checks++;
  }
  // Every newly consumed control is raw input, including presence, type and bytes.
  for (const [group, paths] of [
    ['spec-selection', ['.env.local.example']],
    ['artifact-validation', ['docs/harness/sdd.md', 'docs/specs/README.md', 'docs/specs/templates/spec.template.md', 'docs/specs/templates/work-item.template.md', 'docs/specs/templates/review.template.md', 'docs/rules/domains/README.md', 'docs/rules/domains/new.md']],
    ['execution-v2', ['docs/executions/README.md', 'docs/executions/execution.template.md']],
    ['artifact-validation', ['docs/executions/README.md', 'docs/executions/execution.template.md']],
    ['public-interface', ['package.json', 'AGENTS.md', 'CLAUDE.md', '.codex/config.toml', '.codex/agents/planner.toml', '.agents/skills/verify-from-spec/SKILL.md', '.claude/settings.json', '.claude/rules/sdd.md', '.claude/agents/planner.md', '.claude/skills/verify-from-spec/SKILL.md', 'docs/harness/sdd.md', 'docs/harness/roles/verifier.md']],
  ]) for (const path of paths) {
    const original = path === 'package.json' ? manifest : null;
    const before = groupInput(root, group, {});
    put(root, path, 'control input\n'); const added = groupInput(root, group, {}); assert.notEqual(added, before, path);
    appendFileSync(join(root, path), 'changed\n'); const changed = groupInput(root, group, {}); assert.notEqual(changed, added, path);
    chmodSync(join(root, path), 0o755); assert.notEqual(groupInput(root, group, {}), changed, path);
    rmSync(join(root, path)); if (original) put(root, path, original);
    checks++;
  }
  const bin = join(temp, 'bin'); mkdirSync(bin);
  const cmp = execFileSync('bash', ['-c', 'command -v cmp'], { encoding: 'utf8' }).trim();
  writeFileSync(join(bin, 'cmp'), `#!/bin/sh\nexec ${cmp} "$@"\n`); chmodSync(join(bin, 'cmp'), 0o755);
  const pathEnv = { PATH: `${bin}:${env.PATH}` };
  counts(run(root, ['classifier'], pathEnv), 1, 0);
  appendFileSync(join(bin, 'cmp'), '# changed tool\n'); counts(run(root, ['classifier'], pathEnv), 1, 0);
  for (const tool of ['seq', 'which', 'sleep']) {
    const actual = execFileSync('bash', ['-c', 'command -v "$1"', 'tools', tool], { encoding: 'utf8' }).trim();
    writeFileSync(join(bin, tool), `#!/bin/sh\nexec ${actual} "$@"\n`); chmodSync(join(bin, tool), 0o755);
    counts(run(root, ['classifier'], pathEnv), 1, 0);
    if (tool === 'sleep') {
      counts(run(root, ['classifier'], pathEnv), 0, 1);
      appendFileSync(join(bin, tool), '# changed sleep binary\n'); counts(run(root, ['classifier'], pathEnv), 1, 0);
    }
  }
  // Caller templates and HOME/XDG global attributes and excludes never apply to a fixture.
  const external = join(temp, 'external'), home = join(temp, 'home');
  for (const base of [join(home, '.config'), external]) { put(base, 'git/attributes', '* fixture\n'); put(base, 'git/ignore', 'ignored.txt\n'); }
  put(external, 'templates/hooks/sentinel', 'external template\n');
  const externalEnv = { POLICY_TEST_GIT_INPUTS: '1', HOME: home, GIT_TEMPLATE_DIR: join(external, 'templates'), XDG_CONFIG_HOME: external };
  counts(run(root, ['classifier'], externalEnv), 1, 0);
  put(external, 'templates/hooks/sentinel', 'changed external template\n');
  for (const base of [join(home, '.config'), external]) { put(base, 'git/attributes', '* fixture=changed\n'); put(base, 'git/ignore', 'other\nignored.txt\n'); }
  counts(run(root, ['classifier'], externalEnv), 0, 1);
  // A fresh run sees exactly the allowlisted values and none of the outside batch.
  const absent = Object.keys(outside).filter((key) => /^[A-Za-z_][A-Za-z0-9_]*$/.test(key) && !Object.hasOwn(FIXTURE_ENVIRONMENT_FIXED, key));
  counts(run(root, ['classifier'], { ...outside, TZ: 'Etc/GMT-3', POLICY_TEST_ABSENT: `${absent.join('\n')}\n`,
    POLICY_TEST_PRESENT: 'PATH\nHOME\nTZ\nGIT_CONFIG_KEY_1\n' }, false), 1, 0);
  for (const extra of [{ CI: 'true' }, { GITHUB_ACTIONS: 'true' }]) { const before = records(root).length; counts(run(root, ['classifier'], extra), 1, 0); assert.equal(records(root).length, before); }
  counts(run(root, ['classifier'], {}, false), 1, 0);
  for (let index = 0; index < 2; index++) {
    const lines = readFileSync(log, 'utf8').split('\n').length;
    const direct = spawnSync('bash', ['scripts/harness/test-policy.sh', 'classifier'], { cwd: root, env: { ...env, PINPOP_ROOT_DIR: root, NODE: 'direct-launcher-node', POLICY_TEST_RAW_NODE: 'direct-launcher-node' }, encoding: 'utf8' });
    assert.equal(direct.status, 0, direct.stdout + direct.stderr);
    assert.equal(readFileSync(log, 'utf8').split('\n').length, lines + 1); checks++;
  }
  for (const [index, key] of ['POLICY_TEST_FAIL', 'POLICY_TEST_INTERRUPT', 'POLICY_TEST_DRIFT', 'POLICY_TEST_CONTROL'].entries()) {
    const before = records(root).length;
    const result = run(root, ['classifier'], { TZ: `Etc/GMT+${index + 1}`, [key]: 'classifier' });
    assert.notEqual(result.status, 0, `${key}: ${result.text}`); assert.equal(records(root).length, before); checks++;
    put(root, 'README.md', '# fixture\n');
  }
  const tamper = run(root, ['classifier'], {}, true, ({ plan }) => appendFileSync(plan, ' '));
  assert.notEqual(tamper.status, 0); assert.match(tamper.text, /control drifted/); checks++;
  // Force an exact corrupt/missing/wrong-repository record, then require actual success to replace it.
  rmSync(cache(root), { recursive: true }); counts(run(root, ['classifier']), 1, 0);
  let path = join(cache(root), records(root)[0]); writeFileSync(path, '{broken'); counts(run(root, ['classifier']), 1, 0);
  const record = JSON.parse(readFileSync(path)); record.repository = '/different/repository'; writeFileSync(path, JSON.stringify(record)); counts(run(root, ['classifier']), 1, 0);
  rmSync(path); counts(run(root, ['classifier']), 1, 0);
  const other = join(temp, 'other'); fixture(other); cpSync(cache(root), cache(other), { recursive: true }); counts(run(other, ['classifier']), 1, 0);
  rmSync(cache(root), { recursive: true }); writeFileSync(cache(root), 'unusable store'); counts(run(root, ['classifier']), 1, 0);
  const projectionPath = 'scripts/harness/document-projections.mjs';
  const withoutProjection = groupInput(root, 'dispatcher', {});
  put(root, projectionPath, readFileSync(join(source, 'document-projections.mjs')));
  const withProjection = groupInput(root, 'dispatcher', {});
  assert.notEqual(withProjection, withoutProjection);
  appendFileSync(join(root, projectionPath), '// changed parser\n');
  assert.notEqual(groupInput(root, 'dispatcher', {}), withProjection);
  rmSync(join(root, projectionPath));
  assert.equal(groupInput(root, 'dispatcher', {}), withoutProjection); checks++;

  // The former full spec-selection fixture owns only this dispatcher helper boundary.
  const helperRoot = join(temp, 'dispatcher-helper'); fixture(helperRoot);
  const helper = 'scripts/harness/tests/ci-lanes.sh';
  appendFileSync(join(helperRoot, 'scripts/harness/tests/dispatcher.sh'),
    'source "$(dirname "${BASH_SOURCE[0]}")/ci-lanes.sh"\n');
  put(helperRoot, helper, `printf "helper:first\\n" >>'${log}'\n`);
  commit(helperRoot, 'source dispatcher helper');
  const helperRowsStart = readFileSync(log, 'utf8').trim().split('\n').length;
  counts(run(helperRoot, ['dispatcher']), 1, 0);
  counts(run(helperRoot, ['dispatcher']), 0, 1);
  const helperBefore = groupInput(helperRoot, 'dispatcher', {});
  put(helperRoot, helper, `printf "helper:changed\\n" >>'${log}'\n`);
  commit(helperRoot, 'change only sourced helper');
  assert.notEqual(groupInput(helperRoot, 'dispatcher', {}), helperBefore);
  counts(run(helperRoot, ['dispatcher']), 1, 0);
  assert.match(readFileSync(log, 'utf8'), /helper:changed/);
  put(helperRoot, helper, 'echo helper-failure >&2\nexit 7\n');
  commit(helperRoot, 'fail only sourced helper');
  const successfulRecords = records(helperRoot).sort();
  for (let attempt = 0; attempt < 2; attempt++) {
    const failed = run(helperRoot, ['dispatcher']);
    assert.notEqual(failed.status, 0, failed.text);
    assert.match(failed.stdout, /policy dispatcher: execute/);
    assert.doesNotMatch(failed.stdout, /policy dispatcher: reused/);
    assert.match(failed.stderr, /helper-failure/);
    assert.doesNotMatch(failed.stderr, /identity drift|candidate identity drifted/);
    assert.deepEqual(records(helperRoot).sort(), successfulRecords); checks++;
  }
  const helperRows = readFileSync(log, 'utf8').trim().split('\n').slice(helperRowsStart);
  assert.equal(helperRows.filter(row => row.startsWith('dispatcher:')).length, 4);
  assert.ok(helperRows.every(row => /^(dispatcher|helper):/.test(row)), helperRows.join('\n')); checks++;
  console.log(`policy reuse regression passed (${checks} checks)`);
} finally { rmSync(temp, { recursive: true, force: true }); }
