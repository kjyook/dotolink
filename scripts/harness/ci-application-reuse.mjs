#!/usr/bin/env node
// Private split-application evidence. Receipts never supply executable inputs.
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { appendFileSync, readFileSync, realpathSync, writeFileSync } from 'node:fs';
import { basename, dirname, isAbsolute, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { canonicalJson, canonicalJsonFromArtifactZip, githubRequest } from './post-merge-validation.mjs';
import { REUSE_LANES, REUSE_FALLBACKS, preparedHints, preparedLanePlan, validateReuseDecisions } from './ci-lanes.mjs';
import { ApplicationInputError, applicationInputMatch } from './ci-application-inputs.mjs';

export const APP_RECEIPT_SCHEMA = 'pinpop-ci-application-receipt-v1';
export const APP_CONTROL_VERSION = 'pinpop-ci-application-control-v2';
export const APP_RECEIPT_FILE = 'pinpop-ci-application-receipt.json';
const WORKFLOW = '.github/workflows/harness-check.yml';
const SHA = /^[0-9a-f]{40}$/, DIGEST = /^[0-9a-f]{64}$/;
const DECIMAL = /^[1-9][0-9]{0,31}$/, REPOSITORY = /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/;
const KEYS = ['schema', 'receiptVersion', 'repository', 'lane', 'workflowPath', 'workflowRef',
  'workflowSha', 'workflowBlob', 'runId', 'runAttempt', 'runEvent', 'pullRequestNumber',
  'baseRef', 'baseSha', 'headRepository', 'headSha', 'candidateKind', 'testedCommit', 'testedTree',
  'testedParents', 'controlVersion', 'controlDigest', 'lanePlanDigest', 'toolchain'];
const object = value => value !== null && typeof value === 'object' && !Array.isArray(value);
const sameKeys = (value, keys) => object(value) && JSON.stringify(Object.keys(value).sort()) === JSON.stringify([...keys].sort());
const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');
const same = (left, right) => canonicalJson(left) === canonicalJson(right);
const fail = () => { throw new Error('invalid application receipt'); };
function id(value) {
  if (typeof value === 'number' && (!Number.isSafeInteger(value) || value <= 0)) return '';
  return ['string', 'number'].includes(typeof value) && DECIMAL.test(String(value)) ? String(value) : '';
}
function boundedVersion(value) {
  return typeof value === 'string' && /^[\x20-\x7e]{1,128}$/.test(value);
}
function run(command, args, cwd) {
  return execFileSync(command, args, { cwd, encoding: 'utf8', maxBuffer: 1024 * 1024,
    stdio: ['ignore', 'pipe', 'pipe'], env: { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' } }).trim();
}
function git(args, cwd) { return run('git', args, cwd); }
function localCommit(sha, cwd) {
  if (!SHA.test(sha)) fail();
  return { sha, tree: git(['show', '-s', '--format=%T', sha], cwd),
    parents: git(['show', '-s', '--format=%P', sha], cwd).split(' ').filter(Boolean) };
}
function localObject(commit, path, type, cwd) {
  if (!SHA.test(commit)) fail();
  const match = git(['ls-tree', commit, '--', path], cwd).match(/^(100644|040000) (blob|tree) ([0-9a-f]{40})\t(.+)$/);
  if (!match || match[4] !== path || match[2] !== type || match[1] !== (type === 'blob' ? '100644' : '040000')) fail();
  return { path, type, oid: match[3] };
}
export function applicationControlDigest(commit, cwd = process.cwd()) {
  return sha256(canonicalJson({ version: APP_CONTROL_VERSION, controls: [
    localObject(commit, '.nvmrc', 'blob', cwd), localObject(commit, WORKFLOW, 'blob', cwd),
    localObject(commit, 'scripts/harness', 'tree', cwd),
  ] }));
}
function expectedNode(cwd) {
  const value = readFileSync(join(cwd, '.nvmrc'), 'utf8');
  if (!/^\d+\.\d+\.\d+\n$/.test(value)) fail();
  return `v${value.trim()}`;
}
function checkToolchain(receipt, node) {
  const tools = receipt.toolchain;
  if (tools.node !== node || tools.pnpm !== '11.10.0'
      || (receipt.lane === 'backend' && !/^(?:openjdk|java) 21(?:\.|\s)/.test(tools.java))) fail();
}

export function validateApplicationReceipt(value, lane) {
  if (!sameKeys(value, KEYS) || KEYS.some(key => !['testedParents', 'toolchain'].includes(key) && typeof value[key] !== 'string')) fail();
  if (value.schema !== APP_RECEIPT_SCHEMA || value.receiptVersion !== '1' || value.controlVersion !== APP_CONTROL_VERSION
      || !REUSE_LANES.includes(value.lane) || (lane && value.lane !== lane)
      || !REPOSITORY.test(value.repository) || value.headRepository !== value.repository
      || value.workflowPath !== WORKFLOW || value.candidateKind !== 'pr-head'
      || value.runEvent !== 'pull_request' || value.runAttempt !== '1' || value.baseRef !== 'develop'
      || ['runId', 'pullRequestNumber'].some(key => !DECIMAL.test(value[key]))
      || value.workflowRef !== `${value.repository}/${WORKFLOW}@refs/pull/${value.pullRequestNumber}/merge`
      || ['workflowSha', 'workflowBlob', 'baseSha', 'headSha', 'testedCommit', 'testedTree'].some(key => !SHA.test(value[key]))
      || value.testedCommit !== value.headSha
      || !Array.isArray(value.testedParents) || value.testedParents.length > 8
      || value.testedParents.some(parent => typeof parent !== 'string' || !SHA.test(parent))
      || !DIGEST.test(value.controlDigest) || !DIGEST.test(value.lanePlanDigest)) fail();
  if (!sameKeys(value.toolchain, ['node', 'pnpm', 'java', 'docker'])
      || !boundedVersion(value.toolchain.node) || !/^v\d+\.\d+\.\d+$/.test(value.toolchain.node)
      || !boundedVersion(value.toolchain.pnpm) || !/^\d+\.\d+\.\d+$/.test(value.toolchain.pnpm)
      || value.toolchain.docker !== null
      || (value.lane === 'backend' ? !boundedVersion(value.toolchain.java) : value.toolchain.java !== null)) fail();
  return value;
}
export function applicationReceiptFromZip(bytes, lane) {
  return validateApplicationReceipt(canonicalJsonFromArtifactZip(bytes, APP_RECEIPT_FILE), lane);
}
function readEvent(env) {
  if (!isAbsolute(env.GITHUB_EVENT_PATH || '')) fail();
  const bytes = readFileSync(env.GITHUB_EVENT_PATH);
  if (bytes.length < 1 || bytes.length > 1024 * 1024) fail();
  return JSON.parse(new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes));
}
export function createApplicationReceipt(lane, preparation, options = {}) {
  const cwd = options.cwd || process.cwd(), env = options.env || process.env, event = options.event || readEvent(env);
  const pr = event.pull_request, repository = env.GITHUB_REPOSITORY;
  if (!REUSE_LANES.includes(lane) || env.GITHUB_EVENT_NAME !== 'pull_request' || env.GITHUB_RUN_ATTEMPT !== '1'
      || event.repository?.full_name !== repository || !REPOSITORY.test(repository || '')
      || pr?.base?.ref !== 'develop' || pr.base.repo?.full_name !== repository || pr.head?.repo?.full_name !== repository
      || !id(pr.number) || !SHA.test(pr.base.sha || '') || !SHA.test(pr.head.sha || '')) fail();
  const head = git(['rev-parse', '--verify', 'HEAD^{commit}'], cwd);
  if (head !== pr.head.sha || head !== env.PINPOP_CI_EXPECTED_HEAD || env.PINPOP_BASE_REF !== pr.base.sha) fail();
  const actual = localCommit(head, cwd);
  const toolchain = options.toolchain || { node: process.version, pnpm: run('pnpm', ['--version'], cwd), docker: null,
    java: lane === 'backend' ? run('java', ['--version'], cwd).split('\n')[0] : null };
  const receipt = validateApplicationReceipt({ schema: APP_RECEIPT_SCHEMA, receiptVersion: '1', repository, lane,
    workflowPath: WORKFLOW, workflowRef: env.GITHUB_WORKFLOW_REF, workflowSha: env.GITHUB_WORKFLOW_SHA,
    workflowBlob: localObject(head, WORKFLOW, 'blob', cwd).oid, runId: env.GITHUB_RUN_ID, runAttempt: env.GITHUB_RUN_ATTEMPT,
    runEvent: env.GITHUB_EVENT_NAME, pullRequestNumber: id(pr.number), baseRef: pr.base.ref, baseSha: pr.base.sha,
    headRepository: pr.head.repo.full_name, headSha: head, candidateKind: 'pr-head', testedCommit: head,
    testedTree: actual.tree, testedParents: actual.parents, controlVersion: APP_CONTROL_VERSION,
    controlDigest: applicationControlDigest(head, cwd), lanePlanDigest: preparedLanePlan(preparation, lane), toolchain }, lane);
  checkToolchain(receipt, expectedNode(cwd));
  return receipt;
}

class Fallback extends Error { constructor(reason) { super(reason); this.reason = reason; } }
const fallback = reason => { throw new Fallback(reason); };
function one(values, missing, ambiguous = missing) {
  if (!Array.isArray(values) || values.length > 1) fallback(ambiguous);
  if (values.length === 0) fallback(missing);
  return values[0];
}
function page(value, key, reason) {
  if (!object(value) || !Array.isArray(value[key]) || !Number.isSafeInteger(value.total_count)
      || value.total_count < 0 || value.total_count > 100 || value[key].length !== value.total_count) fallback(reason);
  return value[key];
}
function workflowPath(value) { return typeof value === 'string' ? value.split('@', 1)[0] : ''; }
function pushContext(event, env, actual) {
  if (env.GITHUB_EVENT_NAME !== 'push' || env.GITHUB_REF !== 'refs/heads/develop' || env.GITHUB_RUN_ATTEMPT !== '1'
      || event.ref !== env.GITHUB_REF || event.created !== false || event.deleted !== false || event.forced !== false
      || !SHA.test(event.before || '') || event.after !== actual.sha || env.GITHUB_SHA !== actual.sha
      || !Array.isArray(actual.parents) || actual.parents.length !== 1 || actual.parents[0] !== event.before) {
    fallback(actual.parents?.length !== 1 ? 'fallback_non_squash' : 'fallback_event_shape');
  }
}
function verifyRun(pr, run, repository, now) {
  if (pr.state !== 'closed' || pr.merged !== true || pr.base?.ref !== 'develop' || pr.base.repo?.full_name !== repository
      || pr.head?.repo?.full_name !== repository || !SHA.test(pr.head?.sha || '') || !id(pr.number)) fallback('fallback_base');
  if (!id(run.id) || run.event !== 'pull_request' || workflowPath(run.path) !== WORKFLOW
      || run.head_sha !== pr.head.sha || run.head_repository?.full_name !== repository) fallback('fallback_run_missing');
  if (run.run_attempt !== 1) fallback('fallback_attempt');
  if (run.status !== 'completed' || run.conclusion !== 'success') fallback('fallback_run_not_success');
  const merge = Date.parse(pr.merged_at), start = Date.parse(run.run_started_at), end = Date.parse(run.updated_at);
  if (![merge, start, end, now].every(Number.isFinite) || start < merge - 86400_000
      || start > end || end > merge || merge > now) fallback('fallback_run_not_success');
  return { merge, start, end };
}
async function loadedWorkflowBlob(commit, api) {
  let tree = commit.tree?.sha;
  for (const [index, part] of ['.github', 'workflows', 'harness-check.yml'].entries()) {
    if (!SHA.test(tree || '')) fallback('fallback_receipt');
    const result = await api(`/git/trees/${tree}`);
    if (result.sha !== tree || result.truncated !== false || !Array.isArray(result.tree) || result.tree.length > 100) fallback('fallback_receipt');
    const entry = one(result.tree.filter(value => value.path === part), 'fallback_receipt');
    const leaf = index === 2;
    if (entry.mode !== (leaf ? '100644' : '040000') || entry.type !== (leaf ? 'blob' : 'tree') || !SHA.test(entry.sha || '')) fallback('fallback_receipt');
    tree = entry.sha;
  }
  return tree;
}

// API/Git objects, not receipt assertions, own the tested source identity.
export async function verifyApplicationEvidence({ lane, receipt, pr, run, actual, event, testedCommit,
  workflowCommit, loadedBlob, historicalBase, baseAncestor, currentControlDigest, currentLaneDigest, node,
  cwd, api, inputCache, observation }) {
  validateApplicationReceipt(receipt, lane);
  if (receipt.repository !== event.repository.full_name || receipt.pullRequestNumber !== id(pr.number)
      || receipt.runId !== id(run.id) || receipt.headSha !== pr.head.sha
      || receipt.workflowBlob !== actual.workflowBlob || loadedBlob !== actual.workflowBlob
      || workflowCommit?.sha !== receipt.workflowSha
      // Support a head-loaded workflow or GitHub's merge-loaded workflow. Its
      // whole synthetic tree need not be the actually tested head tree.
      || (workflowCommit.sha !== pr.head.sha && (!Array.isArray(workflowCommit.parents)
        || workflowCommit.parents.length !== 2 || workflowCommit.parents[1]?.sha !== pr.head.sha))) fallback('fallback_receipt');
  if (historicalBase?.sha !== receipt.baseSha || baseAncestor !== true) fallback('fallback_base');
  if (testedCommit?.sha !== pr.head.sha || testedCommit.tree?.sha !== receipt.testedTree
      || !Array.isArray(testedCommit.parents)
      || !same(testedCommit.parents.map(parent => parent.sha), receipt.testedParents)) fallback('fallback_tree');
  if (receipt.controlDigest !== currentControlDigest) fallback('fallback_control_changed');
  if (receipt.lanePlanDigest !== currentLaneDigest) fallback('fallback_plan');
  try { checkToolchain(receipt, node); } catch { fallback('fallback_receipt'); }
  let sourceMatch;
  try {
    sourceMatch = await applicationInputMatch(lane, actual.tree, testedCommit.tree.sha, { cwd, api, cache: inputCache });
  } catch (cause) {
    if (cause instanceof ApplicationInputError) fallback('fallback_tree');
    throw cause; // Preserve API failure; never turn a failed inventory into equality.
  }
  Object.assign(observation, { testedTree: testedCommit.tree.sha, actualTree: actual.tree,
    controlVersion: APP_CONTROL_VERSION, sourceMatch });
  return 'reuse_exact';
}

export async function resolveApplicationLane(lane, currentLaneDigest, options = {}) {
  const env = options.env || process.env, cwd = options.cwd || process.cwd();
  const event = options.event || readEvent(env), repository = env.GITHUB_REPOSITORY, now = options.now ?? Date.now();
  const observation = options.observation || {};
  if (!REUSE_LANES.includes(lane) || !DIGEST.test(currentLaneDigest)) fallback('fallback_plan');
  if (!REPOSITORY.test(repository || '') || event.repository?.full_name !== repository || !env.GITHUB_TOKEN) fallback('fallback_api');
  const head = options.actual?.sha || git(['rev-parse', '--verify', 'HEAD^{commit}'], cwd);
  const actual = options.actual || { ...localCommit(head, cwd), workflowBlob: localObject(head, WORKFLOW, 'blob', cwd).oid };
  pushContext(event, env, actual);
  const currentControlDigest = options.currentControlDigest || applicationControlDigest(actual.sha, cwd);
  const changed = options.controlChanged ?? (applicationControlDigest(event.before, cwd) !== currentControlDigest);
  if (changed) fallback('fallback_control_changed');
  const request = options.request || githubRequest;
  const api = async (path, binary = false) => {
    try { return await request(`/repos/${repository}${path}`, env.GITHUB_TOKEN, { binary }); }
    catch { fallback('fallback_api'); }
  };
  const prs = await api(`/commits/${actual.sha}/pulls?per_page=100`);
  if (!Array.isArray(prs) || prs.length >= 100) fallback('fallback_ambiguous_pr');
  const summary = one(prs, 'fallback_no_pr', 'fallback_ambiguous_pr');
  if (!id(summary.number)) fallback('fallback_ambiguous_pr');
  const pr = await api(`/pulls/${id(summary.number)}`);
  if (id(pr.number) !== id(summary.number) || pr.merge_commit_sha !== actual.sha
      || !SHA.test(pr.head?.sha || '') || pr.head?.repo?.full_name !== repository) fallback('fallback_base');
  const runs = page(await api(`/actions/workflows/${encodeURIComponent(WORKFLOW)}/runs?event=pull_request&head_sha=${pr.head.sha}&per_page=100`),
    'workflow_runs', 'fallback_run_ambiguous');
  const run = one(runs.filter(value => workflowPath(value.path) === WORKFLOW && value.event === 'pull_request'
    && value.head_sha === pr.head.sha && value.head_repository?.full_name === repository), 'fallback_run_missing', 'fallback_run_ambiguous');
  const times = verifyRun(pr, run, repository, now);
  const jobs = page(await api(`/actions/runs/${id(run.id)}/jobs?filter=latest&per_page=100`), 'jobs', 'fallback_run_ambiguous');
  const job = one(jobs.filter(value => value.name === lane), 'fallback_run_missing', 'fallback_run_ambiguous');
  if (job.run_attempt !== 1) fallback('fallback_attempt');
  if (!id(job.id) || id(job.run_id) !== id(run.id) || job.head_sha !== pr.head.sha
      || job.status !== 'completed' || job.conclusion !== 'success') fallback('fallback_run_not_success');
  const start = Date.parse(job.started_at), end = Date.parse(job.completed_at);
  if (![start, end].every(Number.isFinite) || start < times.start || end < start || end > times.end) fallback('fallback_run_not_success');
  Object.assign(observation, { pr: id(pr.number), run: id(run.id), job: id(job.id), head: pr.head.sha,
    queueMs: start - times.start, jobWallMs: end - start, workflowWallMs: times.end - times.start });
  const artifactStart = Date.now();
  const artifacts = page(await api(`/actions/runs/${id(run.id)}/artifacts?per_page=100`), 'artifacts', 'fallback_artifact');
  const artifact = one(artifacts.filter(value => value.name === `pinpop-ci-application-${lane}-${id(run.id)}-1`), 'fallback_artifact');
  if (!id(artifact.id) || artifact.expired !== false || !Number.isSafeInteger(artifact.size_in_bytes)
      || artifact.size_in_bytes <= 0 || artifact.size_in_bytes > 128 * 1024
      || !/^sha256:[0-9a-f]{64}$/.test(artifact.digest || '')
      || id(artifact.workflow_run?.id) !== id(run.id) || artifact.workflow_run?.head_sha !== pr.head.sha
      || !Number.isFinite(Date.parse(artifact.expires_at)) || Date.parse(artifact.expires_at) <= now) fallback('fallback_artifact');
  const archive = await api(`/actions/artifacts/${id(artifact.id)}/zip`, true);
  let receipt;
  try {
    if (!Buffer.isBuffer(archive) || `sha256:${sha256(archive)}` !== artifact.digest) fail();
    receipt = applicationReceiptFromZip(archive, lane);
  } catch { fallback('fallback_receipt'); }
  Object.assign(observation, { artifact: id(artifact.id), artifactDigest: artifact.digest, artifactMs: Date.now() - artifactStart });
  const testedCommit = await api(`/git/commits/${pr.head.sha}`);
  const workflowCommit = receipt.workflowSha === pr.head.sha ? testedCommit : await api(`/git/commits/${receipt.workflowSha}`);
  const loadedBlob = await loadedWorkflowBlob(workflowCommit, api);
  const historicalBase = await api(`/git/commits/${receipt.baseSha}`);
  let baseAncestor = false;
  if (options.baseAncestor) baseAncestor = await options.baseAncestor(receipt.baseSha, event.before);
  else {
    try { git(['merge-base', '--is-ancestor', receipt.baseSha, event.before], cwd); baseAncestor = true; }
    catch { /* Unknown or unrelated history is not equality evidence. */ }
  }
  const decision = await verifyApplicationEvidence({ lane, receipt, pr, run, actual, event, testedCommit, workflowCommit,
    loadedBlob, historicalBase, baseAncestor, currentControlDigest, currentLaneDigest, node: options.node || expectedNode(cwd),
    cwd, api, inputCache: options.inputCache, observation });
  Object.assign(observation, { historicalBase: receipt.baseSha, before: event.before, after: actual.sha, tree: actual.tree,
    controlDigest: currentControlDigest, lanePlanDigest: currentLaneDigest });
  return decision;
}

export async function applicationDecisions(hints, digests, options = {}) {
  const decisions = {}, observations = {}, cache = new Map(), inputCache = new Map();
  const underlying = options.request || githubRequest;
  // Same invocation only. Never accept a persisted/API/artifact success cache.
  const request = (path, token, requestOptions) => {
    const key = `${requestOptions?.binary === true}:${path}`;
    if (!cache.has(key)) cache.set(key, Promise.resolve().then(() => underlying(path, token, requestOptions)));
    return cache.get(key);
  };
  for (const lane of REUSE_LANES) {
    if (hints[lane] === 'false') { decisions[lane] = 'not_selected'; continue; }
    const observation = {}, started = Date.now();
    try { decisions[lane] = await resolveApplicationLane(lane, digests[lane], { ...options, observation, request, inputCache }); }
    catch (cause) { decisions[lane] = cause instanceof Fallback && REUSE_FALLBACKS.includes(cause.reason) ? cause.reason : 'fallback_unknown'; }
    observations[lane] = { ...observation, decisionMs: Date.now() - started };
  }
  validateReuseDecisions(decisions, hints);
  return { decisions, observations };
}

async function main(argv) {
  const [command, ...args] = argv;
  if (command === 'produce' && args.length === 3) {
    const [lane, preparation, output] = args;
    if (!isAbsolute(output) || basename(output) !== APP_RECEIPT_FILE
        || realpathSync(dirname(output)) !== realpathSync(process.env.RUNNER_TEMP || '')) fail();
    const receipt = createApplicationReceipt(lane, preparation), raw = `${canonicalJson(receipt)}\n`;
    if (Buffer.byteLength(raw) > 16 * 1024) fail();
    writeFileSync(output, raw, { flag: 'wx', mode: 0o600 });
    return;
  }
  if (command === 'resolve' && args.length === 1) {
    const hints = await preparedHints(args[0], process.cwd());
    const digests = Object.fromEntries(REUSE_LANES.filter(lane => hints[lane] === 'true').map(lane => [lane, preparedLanePlan(args[0], lane)]));
    const { decisions, observations } = await applicationDecisions(hints, digests);
    for (const lane of REUSE_LANES) {
      process.stdout.write(`${lane}=${decisions[lane]}\n`);
      // Only validated IDs/digests/timings; never raw errors, tokens or payloads.
      const summary = `CI application reuse ${lane}: ${canonicalJson({ decision: decisions[lane], ...observations[lane] })}\n`;
      process.stderr.write(summary);
      if (process.env.GITHUB_STEP_SUMMARY) appendFileSync(process.env.GITHUB_STEP_SUMMARY, summary);
    }
    return;
  }
  throw new Error('invalid private application reuse invocation');
}
if (process.argv[1] && process.argv[1] !== '-' && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2)).catch(() => {
    console.error('error: application reuse command failed'); process.exitCode = 1;
  });
}
