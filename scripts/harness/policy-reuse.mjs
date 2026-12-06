import { execFileSync, spawnSync } from 'node:child_process';
import { createHash, randomUUID } from 'node:crypto';
import { readFileSync, writeFileSync, mkdirSync, mkdtempSync, readdirSync, lstatSync, realpathSync, renameSync, rmSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { tmpdir, release } from 'node:os';
import { fileURLToPath } from 'node:url';
import { CONTAINER_SMOKE_HELPER, policyArguments } from './select-policy-checks.mjs';
import { YOUTUBE_V63_PATHS, PROGRESSIVE_V62_PATHS, INSTAGRAM_AGE_V61_PATHS, RETENTION_NOTIFICATION_V60_PATHS, PET_ACORN_V59_PATHS, MY_HOME_V58_PATHS, COMMUNITY_V57_PATHS, ACORN_PLAYGROUND_V56_PATHS, TIKTOK_V55_PATHS, DAY_ITINERARY_V54_PATHS, NAVER_BOOKMARK_V52_PATHS, ENRICHMENT_EXECUTION_V51_PATHS, DEFERRED_ENRICHMENT_V50_PATHS, AUTO_SAVE_V49_PATHS, SHARED_PHOTO_V48_PATHS, OPERATOR_PHOTO_V47_PATHS, SHARED_PHOTO_V46_PATHS, SHARED_RECOMMENDATION_V45_PATHS, FAILURE_PUSH_V44_PATHS, RECOMMENDATION_V39_PATHS, MY_HOME_V43_PATHS, MY_HOME_V42_PATHS, MY_HOME_V38_PATHS, ASYNC_TRACE_CONTEXT_PATHS, NAVER_REVIEW_V40_PATHS, NAVER_MINIMAL_V37_PATHS, NAVER_JOINT_V36_PATHS, SHARED_ENRICHMENT_V35_PATHS, ANNOUNCEMENTS_SUPPORT_PATHS, TERRAFORM_WORKFLOW, CI_RUNNER_ISOLATION_PATHS, GOCD_POLICY_PATHS, GOCD_CONTROL_PATHS, GOCD_CI_AGENT_PATHS, GOCD_CI_PIPELINE_PATHS, GOCD_CI_COMPATIBILITY_INPUTS, GOCD_INTAKE_PATHS, GOCD_AWS_READ_PATHS, GOCD_PACKAGE_PATHS, GOCD_DEV_PATHS, GOCD_OPS_PATHS, GOCD_WORKFLOW_PATHS, GOCD_POLICY_CONSUMERS } from './select-infra-checks.mjs';

const harness = dirname(fileURLToPath(import.meta.url));
const digest = (value) => createHash('sha256').update(value).digest('hex');
const hashFile = (path) => digest(readFileSync(path));
const git = (root, ...args) => execFileSync('git', args, { cwd: root, encoding: 'utf8', env: { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' } }).trim();
const tools = ['bash', 'git', 'node', 'pnpm', 'cmp', 'sed', 'grep', 'cp', 'mkdir', 'mv', 'rm', 'touch', 'head', 'tail',
  'find', 'sort', 'awk', 'cat', 'cut', 'date', 'stat', 'dirname', 'basename', 'mktemp', 'tr', 'chmod', 'wc', 'env', 'ln', 'uniq', 'seq', 'which', 'sleep'];
// The only caller variables a runner fixture receives. Everything else (agent
// session/window ids, sockets, tokens, launcher metadata, injected shell or
// runtime hooks) is never passed to the fixture, so it is not a result input.
export const FIXTURE_ENVIRONMENT_ALLOWLIST = Object.freeze([
  'PATH', 'HOME', 'USER', 'LOGNAME', 'TMPDIR', 'TZ',
  'LANG', 'LANGUAGE', 'LC_ALL', 'LC_ADDRESS', 'LC_COLLATE', 'LC_CTYPE', 'LC_IDENTIFICATION', 'LC_MEASUREMENT',
  'LC_MESSAGES', 'LC_MONETARY', 'LC_NAME', 'LC_NUMERIC', 'LC_PAPER', 'LC_TELEPHONE', 'LC_TIME',
  'CI', 'GITHUB_ACTIONS', 'CODEBUILD_BUILD_ID',
  'DOCKER_HOST', 'DOCKER_CONTEXT', 'DOCKER_CONFIG', 'DOCKER_CERT_PATH', 'DOCKER_TLS_VERIFY']);
// Synthetic repositories supply their own local config. Do not inherit hooks,
// templates, filters, attributes, excludes or include files from global/system config.
export const FIXTURE_ENVIRONMENT_FIXED = Object.freeze({ GIT_NO_REPLACE_OBJECTS: '1', GIT_CONFIG_NOSYSTEM: '1',
  GIT_CONFIG_GLOBAL: '/dev/null', GIT_TEMPLATE_DIR: '', GIT_ATTR_NOSYSTEM: '1', GIT_CONFIG_COUNT: '2',
  GIT_CONFIG_KEY_0: 'core.attributesFile', GIT_CONFIG_VALUE_0: '/dev/null',
  GIT_CONFIG_KEY_1: 'core.excludesFile', GIT_CONFIG_VALUE_1: '/dev/null' });
const closedKeys = new Set([...FIXTURE_ENVIRONMENT_ALLOWLIST, ...Object.keys(FIXTURE_ENVIRONMENT_FIXED), 'PINPOP_ROOT_DIR']);
function assertClosedEnvironment(env) {
  const extra = Object.keys(env).filter((key) => !closedKeys.has(key));
  if (extra.length) throw new Error(`fixture environment has unregistered keys: ${extra.sort().join(', ')}`);
}
export function fixtureEnvironment(root, source = process.env) {
  const env = {};
  for (const key of FIXTURE_ENVIRONMENT_ALLOWLIST) if (Object.hasOwn(source, key) && source[key] !== undefined) env[key] = source[key];
  Object.assign(env, FIXTURE_ENVIRONMENT_FIXED, { PINPOP_ROOT_DIR: root });
  assertClosedEnvironment(env);
  return env;
}
function environmentInput(root, env) {
  assertClosedEnvironment(env);
  const binaries = tools.map((tool) => {
    const path = execFileSync('bash', ['-c', 'command -v "$1"', 'policy-tools', tool], { env, encoding: 'utf8' }).trim();
    const physical = realpathSync(path);
    return [tool, physical, hashFile(physical)];
  });
  // macOS /usr/bin/git can be a stable shim selecting a different toolchain.
  const gitVersion = execFileSync('git', ['--version'], { env, encoding: 'utf8' }).trim();
  const gitExecPath = realpathSync(execFileSync('git', ['--exec-path'], { env, encoding: 'utf8' }).trim());
  const gitEngine = realpathSync(join(gitExecPath, 'git'));
  // PATH is represented by resolved tools, so pnpm's per-worktree .bin prefix
  // cannot invalidate identical effective tools when preparation uses literal node.
  return { env: Object.entries(env).filter(([key]) => !['PINPOP_ROOT_DIR', 'PATH'].includes(key)).sort(),
    binaries, git: [gitVersion, gitExecPath, gitEngine, hashFile(gitEngine)],
    platform: [process.platform, process.arch, process.version, release()] };
}
function addInput(root, path, result, recursive = true) {
  let stat;
  try { stat = lstatSync(join(root, path)); }
  catch (error) { if (error.code === 'ENOENT') { result.push([path, 'missing']); return; } throw error; }
  if (stat.isSymbolicLink() || (!stat.isDirectory() && !stat.isFile())) throw new Error(`unregistered input type: ${path}`);
  result.push([path, stat.isDirectory() ? 'directory' : 'file', stat.mode & 0o777,
    stat.isFile() ? hashFile(join(root, path)) : null]);
  if (stat.isDirectory() && recursive) for (const name of readdirSync(join(root, path)).sort()) addInput(root, `${path}/${name}`, result);
}
export function groupInput(root, group, environment) {
  const files = [];
  if (GOCD_POLICY_CONSUMERS.includes(group)) for (const path of CI_RUNNER_ISOLATION_PATHS) addInput(root,path,files);
  if (GOCD_POLICY_CONSUMERS.includes(group)) for (const path of GOCD_CI_COMPATIBILITY_INPUTS) addInput(root,path,files);
  if (GOCD_POLICY_CONSUMERS.includes(group)) for (const path of [...GOCD_POLICY_PATHS, ...GOCD_CONTROL_PATHS, ...GOCD_CI_AGENT_PATHS, ...GOCD_CI_PIPELINE_PATHS, ...GOCD_INTAKE_PATHS, ...GOCD_AWS_READ_PATHS, ...GOCD_PACKAGE_PATHS, ...GOCD_DEV_PATHS, ...GOCD_OPS_PATHS, ...GOCD_WORKFLOW_PATHS]) addInput(root, path, files);
  // Conservatively include all runtime modules. spec-selection copies the whole Harness tree.
  for (const name of readdirSync(join(root, 'scripts/harness')).sort()) {
    if (name !== 'tests' || group === 'spec-selection') addInput(root, `scripts/harness/${name}`, files);
  }
  if (group !== 'spec-selection') for (const name of ['run.sh', 'lib.sh', `${group}.sh`]) addInput(root, `scripts/harness/tests/${name}`, files);
  if (group === 'dispatcher') addInput(root, 'scripts/harness/tests/ci-lanes.sh', files);
  if (group !== 'spec-selection') for (const name of readdirSync(join(root, 'scripts/harness/tests')).sort()) {
    if (!name.endsWith('.sh')) addInput(root, `scripts/harness/tests/${name}`, files);
  }
  if (['shared-selection', 'spec-selection', 'public-interface', 'dispatcher'].includes(group)) addInput(root, 'package.json', files);
  if (group === 'artifact-validation') for (const path of ['docs/harness/sdd.md', 'docs/specs/README.md', 'docs/specs/templates', 'docs/rules/domains']) addInput(root, path, files);
  if (['artifact-validation', 'execution-v2'].includes(group)) for (const path of ['docs/executions/README.md', 'docs/executions/execution.template.md', 'docs/executions/paid-work-pilot.template.md']) addInput(root, path, files);
  if (group === 'public-interface') for (const path of ['AGENTS.md', 'CLAUDE.md', '.codex/config.toml', '.codex/agents', '.agents/skills',
    '.claude/settings.json', '.claude/rules', '.claude/agents', '.claude/skills', 'docs/harness/sdd.md', 'docs/harness/roles']) addInput(root, path, files);
  if (['classifier', 'spec-selection', 'public-interface', 'dispatcher'].includes(group)) for (const path of ['.github/workflows/harness-check.yml', '.github/workflows/container-smoke.yml', '.github/workflows/postgresql-local.yml']) addInput(root, path, files);
  if (['spec-selection', 'dispatcher'].includes(group)) addInput(root, CONTAINER_SMOKE_HELPER, files);
  if (['spec-selection', 'dispatcher'].includes(group)) addInput(root, TERRAFORM_WORKFLOW, files);
  if (['spec-selection', 'dispatcher'].includes(group)) addInput(root, 'docker-compose.dev.yml', files);
  if (group === 'spec-selection') addInput(root, '.env.local.example', files);
  if (['spec-selection', 'dispatcher'].includes(group)) for (const path of [...YOUTUBE_V63_PATHS, ...PROGRESSIVE_V62_PATHS, ...INSTAGRAM_AGE_V61_PATHS, ...RETENTION_NOTIFICATION_V60_PATHS, ...PET_ACORN_V59_PATHS, 'backend/src/main/resources/myhome/pet-acorn-catalog-v59.txt', 'backend/src/main/resources/myhome/pet-acorn-catalog-query.sql', ...MY_HOME_V58_PATHS, 'backend/src/main/resources/myhome/catalog-v58.txt', ...COMMUNITY_V57_PATHS, ...ACORN_PLAYGROUND_V56_PATHS, ...TIKTOK_V55_PATHS, ...DAY_ITINERARY_V54_PATHS, ...NAVER_BOOKMARK_V52_PATHS, ...ENRICHMENT_EXECUTION_V51_PATHS, ...DEFERRED_ENRICHMENT_V50_PATHS, ...AUTO_SAVE_V49_PATHS, ...SHARED_PHOTO_V48_PATHS, ...OPERATOR_PHOTO_V47_PATHS, ...SHARED_PHOTO_V46_PATHS, ...SHARED_RECOMMENDATION_V45_PATHS, ...FAILURE_PUSH_V44_PATHS, 'docs/runbooks/native-share-ready-auto-save.md', 'docs/runbooks/extraction-failure-push.md', ...RECOMMENDATION_V39_PATHS, ...MY_HOME_V43_PATHS, 'backend/src/main/resources/myhome/catalog-v43.txt', ...MY_HOME_V42_PATHS, 'backend/src/main/resources/myhome/catalog-v42.txt', ...MY_HOME_V38_PATHS, ...ASYNC_TRACE_CONTEXT_PATHS, ...NAVER_REVIEW_V40_PATHS, ...NAVER_MINIMAL_V37_PATHS, ...NAVER_JOINT_V36_PATHS, ...SHARED_ENRICHMENT_V35_PATHS, ...ANNOUNCEMENTS_SUPPORT_PATHS,
    'infra/postgresql/tests/source-context-cache-flights-v24.sh', 'infra/postgresql/tests/neutral-place-enrichment-v31.sh',
    'infra/postgresql/tests/naver-service-policy-v32.sh']) addInput(root, path, files);
  if (['spec-selection', 'dispatcher'].includes(group)) for (const path of ['.nvmrc', 'pnpm-workspace.yaml', 'pnpm-lock.yaml', 'turbo.json', 'patches/maplibre-react-native-11.3.6.patch', 'frontend/apps/web/package.json', 'frontend/apps/native/package.json', 'frontend/packages/design-system/package.json', 'infra/postgresql/sql/V9__add_saved_place_library_user_state.sql', 'infra/aws-dev/runtime/tests/source-integrity-smoke.sh']) addInput(root, path, files);
  return digest(JSON.stringify({ version: 1, group, files, environment }));
}

// The caller creates this private context from its already frozen plan/identity.
// There is deliberately no option to import a caller-provided successful result.
export function createPolicyContext(path, root, plan, identity, refs, controls) {
  writeFileSync(path, JSON.stringify({ root: realpathSync(root), plan, identity, refs,
    controls: [...new Set([...controls, plan, identity])].map((file) => [file, hashFile(file)]) }) + '\n');
}
function cacheLocation(root) {
  const repository = realpathSync(resolve(root, git(root, 'rev-parse', '--git-common-dir')));
  return { repository, directory: join(repository, 'pinpop-policy-results', 'v1') };
}
function readResult(cache, group, input) {
  const path = join(cache.directory, group, `${input}.json`);
  try {
    if (!lstatSync(path).isFile()) return { reason: 'unusable record' };
    const record = JSON.parse(readFileSync(path, 'utf8'));
    if (record.version !== 1 || record.repository !== cache.repository || record.group !== group || record.input !== input
        || record.result !== 'Pass' || record.exitCode !== 0 || record.command !== `bash scripts/harness/test-policy.sh ${group}`
        || typeof record.completedAt !== 'string' || !Number.isFinite(Date.parse(record.completedAt))
        || !Number.isFinite(record.seconds) || record.seconds < 0) return { reason: 'invalid record' };
    return { record };
  } catch (error) { return { reason: error.code === 'ENOENT' ? 'no matching result' : 'unreadable record' }; }
}
function saveResult(cache, record) {
  let temporary;
  try {
    const directory = join(cache.directory, record.group);
    mkdirSync(directory, { recursive: true, mode: 0o700 });
    temporary = join(directory, `.pending-${randomUUID()}`);
    writeFileSync(temporary, JSON.stringify(record) + '\n', { flag: 'wx', mode: 0o600 });
    renameSync(temporary, join(directory, `${record.input}.json`));
  } catch { console.log(`policy ${record.group}: result store unavailable; next invocation will execute`); }
  finally { if (temporary) { try { rmSync(temporary, { force: true }); } catch {} } }
}
export function runPolicy(contextPath) {
  const bytes = readFileSync(contextPath), context = JSON.parse(bytes);
  const root = realpathSync(context.root);
  if (root !== realpathSync(join(harness, '../..')) || root !== realpathSync(git(root, 'rev-parse', '--show-toplevel'))) {
    throw new Error('policy context must identify this physical Harness worktree');
  }
  const temp = mkdtempSync(join(tmpdir(), 'pinpop-policy-identity-'));
  const assertIdentity = () => {
    if (!readFileSync(contextPath).equals(bytes)) throw new Error('policy context drifted');
    for (const [path, hash] of context.controls) if (hashFile(path) !== hash) throw new Error('policy control drifted');
    execFileSync(process.execPath, [join(harness, 'candidate-identity.mjs'), join(temp, 'identity'), ...context.refs], { cwd: root });
    if (!readFileSync(join(temp, 'identity')).equals(readFileSync(context.identity))) throw new Error('policy candidate identity drifted');
  };
  try {
    assertIdentity();
    const plan = JSON.parse(readFileSync(context.plan, 'utf8'));
    policyArguments(plan.policy);
    if (typeof plan.policyReuse !== 'boolean') throw new Error('invalid policy reuse authority');
    const ci = ['CI', 'GITHUB_ACTIONS', 'CODEBUILD_BUILD_ID'].some((key) => process.env[key] && process.env[key] !== 'false' && process.env[key] !== '0');
    const env = fixtureEnvironment(root);
    let cache, unavailable;
    if (plan.policyReuse && !ci) {
      try { cache = cacheLocation(root); }
      catch (error) { unavailable = error.message; }
    }
    let executed = 0, reused = 0;
    for (const group of plan.policy.groups) {
      assertIdentity();
      let input, hit, reason = ci ? 'CI fresh' : !plan.policyReuse ? 'explicit/legacy fresh' : 'no matching result';
      if (plan.policyReuse && !ci) {
        try {
          if (!cache) throw new Error(unavailable);
          input = groupInput(root, group, environmentInput(root, env));
          ({ record: hit, reason } = readResult(cache, group, input));
        } catch (error) { reason = `inputs unavailable (${error.message})`; }
      }
      if (hit) {
        reused++;
        console.log(`policy ${group}: reused; original command=${hit.command}; result=Pass; completed=${hit.completedAt}; seconds=${hit.seconds}`);
      } else {
        console.log(`policy ${group}: execute (${reason}); command=bash scripts/harness/test-policy.sh ${group}`);
        const start = performance.now();
        // One runner process means one Bash namespace, traps and runner-owned temp directory.
        const result = spawnSync('bash', [join(harness, 'test-policy.sh'), group], { cwd: root, env, stdio: 'inherit' });
        if (result.error || result.signal || result.status !== 0) throw new Error(`policy ${group} failed (${result.signal || result.status || result.error?.message})`);
        const seconds = Number(((performance.now() - start) / 1000).toFixed(3));
        executed++;
        assertIdentity();
        if (input) {
          const after = groupInput(root, group, environmentInput(root, env));
          if (input !== after) throw new Error(`policy ${group} input drifted`);
          assertIdentity();
          // A later, independent group's failure does not erase this actual Pass.
          saveResult(cache, { version: 1, repository: cache.repository, group, input, result: 'Pass', exitCode: 0,
            command: `bash scripts/harness/test-policy.sh ${group}`, completedAt: new Date().toISOString(), seconds });
        }
        console.log(`policy ${group}: executed Pass; seconds=${seconds}`);
      }
      if (hit && input !== groupInput(root, group, environmentInput(root, env))) throw new Error(`policy ${group} input drifted`);
      assertIdentity();
    }
    assertIdentity();
    console.log(`harness policy selection passed (executed=${executed}; reused=${reused})`);
    return { executed, reused };
  } finally { rmSync(temp, { recursive: true, force: true }); }
}

if (process.argv[1] && process.argv[1] !== '-' && fileURLToPath(import.meta.url) === realpathSync(process.argv[1])) {
  try {
    const [command, ...args] = process.argv.slice(2);
    if (command === 'prepare' && args.length >= 9) {
      const [path, root, plan, identity, ...rest] = args;
      createPolicyContext(path, root, plan, identity, rest.slice(0, 4), rest.slice(4));
    } else if (command === 'run' && args.length === 1) runPolicy(args[0]);
    else throw new Error('invalid private policy runner arguments');
  } catch (error) { console.error(`error: ${error.message}`); process.exitCode = 1; }
}
