#!/usr/bin/env node
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { appendFileSync, lstatSync, readFileSync, realpathSync, writeFileSync } from 'node:fs';
import { dirname, isAbsolute } from 'node:path';
import { inflateRawSync } from 'node:zlib';
import { fileURLToPath } from 'node:url';

export const RECEIPT_SCHEMA = 'pinpop-ci-validation-receipt-v1';
export const RECEIPT_VERSION = '1';
export const CONTROL_VERSION = 'pinpop-ci-validation-control-v1';
export const RECEIPT_FILE = 'pinpop-ci-validation-receipt.json';
export const MAX_RECEIPT_BYTES = 16 * 1024;

export const LANES = Object.freeze({
  harness: Object.freeze({
    workflowPath: '.github/workflows/harness-check.yml',
    jobName: 'harness',
    candidateKind: 'pr-head',
    plan: true,
  }),
  container: Object.freeze({
    workflowPath: '.github/workflows/container-smoke.yml',
    jobName: 'smoke',
    candidateKind: 'synthetic-merge',
    plan: false,
  }),
  postgresql: Object.freeze({
    workflowPath: '.github/workflows/postgresql-local.yml',
    jobName: 'local-compose',
    candidateKind: 'synthetic-merge',
    plan: false,
  }),
});

const SHA = /^[0-9a-f]{40}$/;
const DIGEST = /^[0-9a-f]{64}$/;
const DECIMAL = /^(?:0|[1-9][0-9]*)$/;
const REPOSITORY = /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/;
const RECEIPT_KEYS = Object.freeze([
  'baseRef', 'baseSha', 'candidateKind', 'controlDigest', 'controlVersion',
  'headRepository', 'headSha', 'heavyPlanDigest', 'lane', 'pullRequestNumber',
  'receiptVersion', 'repository', 'runAttempt', 'runEvent', 'runId', 'schema',
  'testedCommit', 'testedParents', 'testedTree', 'toolchain', 'workflowBlob',
  'workflowPath', 'workflowRef', 'workflowSha',
].sort());
const TOOLCHAIN_KEYS = Object.freeze(['docker', 'java', 'node', 'pnpm']);
const FALLBACKS = new Set([
  'fallback_event_shape', 'fallback_no_pr', 'fallback_ambiguous_pr',
  'fallback_non_squash', 'fallback_base', 'fallback_run_missing',
  'fallback_run_ambiguous', 'fallback_run_not_success', 'fallback_attempt',
  'fallback_artifact', 'fallback_receipt', 'fallback_tree',
  'fallback_control_changed', 'fallback_plan', 'fallback_api', 'fallback_unknown',
]);

function plainObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
    && Object.getPrototypeOf(value) === Object.prototype;
}

export function canonicalJson(value) {
  const normalize = (entry) => {
    if (entry === null || typeof entry === 'string' || typeof entry === 'boolean') return entry;
    if (typeof entry === 'number' && Number.isSafeInteger(entry)) return entry;
    if (Array.isArray(entry)) return entry.map(normalize);
    if (!plainObject(entry)) throw new Error('canonical JSON contains an unsupported value');
    return Object.fromEntries(Object.keys(entry).sort().map((key) => [key, normalize(entry[key])]));
  };
  return JSON.stringify(normalize(value));
}

function exactKeys(value, keys, label) {
  if (!plainObject(value) || JSON.stringify(Object.keys(value).sort()) !== JSON.stringify([...keys].sort())) {
    throw new Error(`${label} has an invalid key set`);
  }
}

function boundedString(value, label, maximum = 256) {
  if (typeof value !== 'string' || value.length === 0 || value.length > maximum
      || /[^\x20-\x7e]/.test(value)) throw new Error(`${label} is invalid`);
  return value;
}

function boundedDecimalIdentity(value) {
  const text = value === undefined || value === null ? '' : String(value);
  return text.length <= 32 && DECIMAL.test(text) ? text : '';
}

function boundedShaIdentity(value) {
  return typeof value === 'string' && SHA.test(value) ? value : '';
}

function clockTick(clock) {
  const value = clock();
  return Number.isFinite(value) ? value : 0;
}

function elapsedMs(start, end) {
  const value = Math.round(end - start);
  return Number.isSafeInteger(value) && value >= 0 ? value : 0;
}

function observeRun(observation, workflowRun, workflowJob) {
  observation.runId = boundedDecimalIdentity(workflowRun?.id);
  observation.jobId = boundedDecimalIdentity(workflowJob?.id);
  const createdAt = Date.parse(workflowRun?.created_at);
  const jobStartedAt = Date.parse(workflowJob?.started_at);
  const jobCompletedAt = Date.parse(workflowJob?.completed_at);
  const workflowCompletedAt = Date.parse(workflowRun?.updated_at);
  if ([createdAt, jobStartedAt, jobCompletedAt, workflowCompletedAt].every(Number.isFinite)
      && createdAt <= jobStartedAt && jobStartedAt <= jobCompletedAt
      && jobCompletedAt <= workflowCompletedAt) {
    observation.queueMs = jobStartedAt - createdAt;
    observation.activeMs = jobCompletedAt - jobStartedAt;
    observation.wallMs = workflowCompletedAt - createdAt;
  }
}

function emptyObservation(laneName, env) {
  return {
    activeMs: null,
    afterSha: '',
    artifactMs: null,
    beforeSha: '',
    developRunId: boundedDecimalIdentity(env.GITHUB_RUN_ID),
    gateMs: null,
    headSha: '',
    jobId: '',
    lane: Object.hasOwn(LANES, laneName) ? laneName : 'unknown',
    prNumber: '',
    queueMs: null,
    runId: '',
    treeSha: '',
    wallMs: null,
  };
}

export function validateReceipt(value, expectedLane = undefined) {
  exactKeys(value, RECEIPT_KEYS, 'receipt');
  for (const key of RECEIPT_KEYS) {
    if (!['testedParents', 'toolchain', 'heavyPlanDigest'].includes(key) && typeof value[key] !== 'string') {
      throw new Error('receipt scalar field type is invalid');
    }
  }
  if (value.schema !== RECEIPT_SCHEMA || value.receiptVersion !== RECEIPT_VERSION
      || value.controlVersion !== CONTROL_VERSION) throw new Error('receipt version is not accepted');
  if (!Object.hasOwn(LANES, value.lane) || (expectedLane && value.lane !== expectedLane)) {
    throw new Error('receipt lane is invalid');
  }
  const lane = LANES[value.lane];
  if (!REPOSITORY.test(value.repository) || !REPOSITORY.test(value.headRepository)) {
    throw new Error('receipt repository is invalid');
  }
  if (value.workflowPath !== lane.workflowPath || boundedString(value.workflowRef, 'workflowRef', 512) !== value.workflowRef
      || !SHA.test(value.workflowSha) || !SHA.test(value.workflowBlob)) throw new Error('receipt workflow identity is invalid');
  if (!DECIMAL.test(value.runId) || !DECIMAL.test(value.runAttempt)
      || !DECIMAL.test(value.pullRequestNumber) || value.runEvent !== 'pull_request') {
    throw new Error('receipt run identity is invalid');
  }
  if (value.baseRef !== 'develop' || !SHA.test(value.baseSha) || !SHA.test(value.headSha)) {
    throw new Error('receipt branch identity is invalid');
  }
  if (value.candidateKind !== lane.candidateKind || !SHA.test(value.testedCommit)
      || !SHA.test(value.testedTree) || !Array.isArray(value.testedParents)
      || value.testedParents.length > 8 || value.testedParents.some((parent) => typeof parent !== 'string' || !SHA.test(parent))) {
    throw new Error('receipt candidate identity is invalid');
  }
  if (lane.candidateKind === 'synthetic-merge' && value.testedParents.length !== 2) {
    throw new Error('synthetic receipt must contain two ordered parents');
  }
  if (!DIGEST.test(value.controlDigest)) throw new Error('receipt control digest is invalid');
  if (lane.plan ? typeof value.heavyPlanDigest !== 'string' || !DIGEST.test(value.heavyPlanDigest) : value.heavyPlanDigest !== null) {
    throw new Error('receipt plan digest is invalid');
  }
  exactKeys(value.toolchain, TOOLCHAIN_KEYS, 'toolchain');
  for (const key of TOOLCHAIN_KEYS) {
    if (value.toolchain[key] !== null) boundedString(value.toolchain[key], `toolchain.${key}`, 128);
  }
  if (!/^v[0-9]+\.[0-9]+\.[0-9]+/.test(value.toolchain.node || '')
      || (lane.plan
        ? value.toolchain.pnpm === null || value.toolchain.docker !== null
        : value.toolchain.docker === null || value.toolchain.pnpm !== null || value.toolchain.java !== null)) {
    throw new Error('receipt toolchain identity is invalid');
  }
  return value;
}

function run(command, args, cwd) {
  return execFileSync(command, args, {
    cwd,
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe'],
    maxBuffer: 1024 * 1024,
    env: { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' },
  }).trim();
}

function git(args, cwd) {
  return run('git', args, cwd);
}

function gitObject(commit, path, expectedType, cwd) {
  if (!SHA.test(commit)) throw new Error('invalid commit identity');
  const raw = git(['ls-tree', commit, '--', path], cwd);
  const match = raw.match(/^(100644|040000) (blob|tree) ([0-9a-f]{40})\t(.+)$/);
  if (!match || match[4] !== path || match[2] !== expectedType
      || (expectedType === 'blob' && match[1] !== '100644')
      || (expectedType === 'tree' && match[1] !== '040000')) {
    throw new Error(`required control is not a regular ${expectedType}: ${path}`);
  }
  return { path, type: expectedType, oid: match[3] };
}

export function controlDescriptor(commit, laneName, cwd = process.cwd()) {
  if (!Object.hasOwn(LANES, laneName)) throw new Error('unknown validation lane');
  const lane = LANES[laneName];
  const controls = [
    gitObject(commit, '.nvmrc', 'blob', cwd),
    gitObject(commit, lane.workflowPath, 'blob', cwd),
    gitObject(commit, 'scripts/harness/post-merge-validation.mjs', 'blob', cwd),
  ];
  if (lane.plan) controls.push(gitObject(commit, 'scripts/harness', 'tree', cwd));
  return { version: CONTROL_VERSION, controls };
}

export function controlDigest(commit, laneName, cwd = process.cwd()) {
  return createHash('sha256').update(canonicalJson(controlDescriptor(commit, laneName, cwd))).digest('hex');
}

export function controlChanged(before, after, laneName, cwd = process.cwd()) {
  try {
    return canonicalJson(controlDescriptor(before, laneName, cwd))
      !== canonicalJson(controlDescriptor(after, laneName, cwd));
  } catch {
    return true;
  }
}

function readCanonicalDigest(path, label) {
  const raw = readFileSync(path, 'utf8');
  if (!/^([0-9a-f]{64})\n$/.test(raw)) throw new Error(`${label} is invalid`);
  return raw.slice(0, -1);
}

function safeOutput(path) {
  if (!isAbsolute(path)) throw new Error('output path must be absolute');
  const parent = dirname(path);
  realpathSync(parent);
  try {
    lstatSync(path);
    throw new Error('output path already exists');
  } catch (cause) {
    if (cause?.code !== 'ENOENT') throw cause;
  }
  return path;
}

function readEvent() {
  const path = process.env.GITHUB_EVENT_PATH;
  if (!path || !isAbsolute(path)) throw new Error('GitHub event path is missing');
  const bytes = readFileSync(path);
  if (bytes.length === 0 || bytes.length > 1024 * 1024) throw new Error('GitHub event payload is invalid');
  return JSON.parse(new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes));
}

function commandVersion(command, args) {
  try {
    const value = run(command, args, process.cwd()).replace(/\s+/g, ' ').slice(0, 128);
    return value && /^[\x20-\x7e]+$/.test(value) ? value : null;
  } catch {
    return null;
  }
}

export function receiptBaseSha(laneName, declaredBaseSha, parents) {
  const lane = LANES[laneName];
  if (!lane || !SHA.test(declaredBaseSha || '') || !Array.isArray(parents)
      || parents.some((parent) => !SHA.test(parent))) {
    throw new Error('receipt base identity is invalid');
  }
  if (lane.candidateKind === 'synthetic-merge') {
    if (parents.length !== 2) throw new Error('receipt base identity is invalid');
    return parents[0];
  }
  return declaredBaseSha;
}

export function createReceipt(laneName, options = {}) {
  const cwd = options.cwd || process.cwd();
  const env = options.env || process.env;
  const event = options.event || readEvent();
  const lane = LANES[laneName];
  if (!lane) throw new Error('unknown validation lane');
  const pr = event.pull_request;
  if (!plainObject(pr) || event.action === undefined) throw new Error('receipt requires a pull request event');
  const repository = event.repository?.full_name;
  const headRepository = pr.head?.repo?.full_name;
  const declaredBaseSha = pr.base?.sha;
  const headSha = pr.head?.sha;
  if (!REPOSITORY.test(repository || '') || repository !== env.GITHUB_REPOSITORY
      || headRepository !== repository || pr.base?.ref !== 'develop'
      || !SHA.test(declaredBaseSha || '') || !SHA.test(headSha || '')) throw new Error('pull request identity is invalid');
  const commit = git(['rev-parse', '--verify', 'HEAD^{commit}'], cwd);
  const tree = git(['show', '-s', '--format=%T', commit], cwd);
  const parentsRaw = git(['show', '-s', '--format=%P', commit], cwd);
  const parents = parentsRaw ? parentsRaw.split(' ') : [];
  if (lane.candidateKind === 'pr-head' ? commit !== headSha
    : parents.length !== 2 || parents[1] !== headSha) {
    throw new Error('checked out candidate does not match the lane contract');
  }
  const baseSha = receiptBaseSha(laneName, declaredBaseSha, parents);
  const workflowBlob = gitObject(commit, lane.workflowPath, 'blob', cwd).oid;
  const planDigest = lane.plan
    ? readCanonicalDigest(options.planDigestPath || env.PINPOP_VALIDATION_PLAN_DIGEST_FILE, 'Harness plan digest')
    : null;
  const javaRequired = lane.plan ? env.PINPOP_RECEIPT_JAVA_REQUIRED : 'false';
  if (!['true', 'false'].includes(javaRequired)) throw new Error('Harness Java requirement is invalid');
  const java = javaRequired === 'true' ? commandVersion('java', ['--version']) : null;
  if (javaRequired === 'true' && java === null) throw new Error('required Harness Java identity is unavailable');
  const toolchain = options.toolchain || {
    node: process.version,
    pnpm: lane.plan ? commandVersion('pnpm', ['--version']) : null,
    docker: lane.plan ? null : commandVersion('docker', ['version', '--format', '{{.Client.Version}}/{{.Server.Version}}']),
    java,
  };
  const receipt = {
    schema: RECEIPT_SCHEMA,
    repository,
    lane: laneName,
    workflowPath: lane.workflowPath,
    workflowRef: env.GITHUB_WORKFLOW_REF,
    workflowSha: env.GITHUB_WORKFLOW_SHA,
    workflowBlob,
    runId: env.GITHUB_RUN_ID,
    runAttempt: env.GITHUB_RUN_ATTEMPT,
    runEvent: env.GITHUB_EVENT_NAME,
    pullRequestNumber: String(pr.number),
    baseRef: pr.base.ref,
    baseSha,
    headSha,
    headRepository,
    candidateKind: lane.candidateKind,
    testedCommit: commit,
    testedTree: tree,
    testedParents: parents,
    receiptVersion: RECEIPT_VERSION,
    controlVersion: CONTROL_VERSION,
    controlDigest: controlDigest(commit, laneName, cwd),
    toolchain,
    heavyPlanDigest: planDigest,
  };
  validateReceipt(receipt, laneName);
  return receipt;
}

function readLines(path) {
  const raw = readFileSync(path, 'utf8');
  if (raw !== '' && (!raw.endsWith('\n') || raw.endsWith('\n\n'))) throw new Error(`invalid plan file: ${path}`);
  return raw === '' ? [] : raw.slice(0, -1).split('\n');
}

export async function planDigestFromPreparation(tmpDir, inputs) {
  const { readPolicyPaths, selectPolicy } = await import('./select-policy-checks.mjs');
  const profiles = readLines(inputs.profileFile);
  const backendSelectors = readLines(`${tmpDir}/backend-selectors`);
  const impact = JSON.parse(readFileSync(`${tmpDir}/impact.json`, 'utf8'));
  let finalized = null;
  try {
    finalized = JSON.parse(readFileSync(`${tmpDir}/spec-plan/plan.json`, 'utf8'));
    delete finalized.reasons;
  } catch (cause) {
    if (cause?.code !== 'ENOENT') throw cause;
  }
  const quickPolicy = finalized === null
    ? selectPolicy(readPolicyPaths(`${tmpDir}/paths.nul`), { quick: true })
    : null;
  const descriptor = {
    version: 'pinpop-ci-harness-plan-v1',
    mode: inputs.mode,
    breadth: inputs.breadth,
    profiles,
    repository: inputs.repository === 'repository=1',
    backendAggregate: inputs.backendAggregate === 'backend-aggregate=1',
    sharedExports: inputs.sharedExports === 'exports=1',
    sharedSubsumed: inputs.sharedSubsumed === 'subsumed=1',
    backendSelectors,
    impact,
    finalized,
    quickPolicy,
  };
  return createHash('sha256').update(canonicalJson(descriptor)).digest('hex');
}

function crc32(bytes) {
  let crc = 0xffffffff;
  for (const byte of bytes) {
    crc ^= byte;
    for (let bit = 0; bit < 8; bit += 1) crc = (crc >>> 1) ^ ((crc & 1) ? 0xedb88320 : 0);
  }
  return (crc ^ 0xffffffff) >>> 0;
}

function u16(buffer, offset) { return buffer.readUInt16LE(offset); }
function u32(buffer, offset) { return buffer.readUInt32LE(offset); }

export function receiptFromArtifactZip(input, expectedLane) {
  const parsed = canonicalJsonFromArtifactZip(input, RECEIPT_FILE);
  return validateReceipt(parsed, expectedLane);
}

// Shared bounded transport boundary, not a schema/version acceptance switch.
// Each consumer still validates its own exact schema after unpacking.
export function canonicalJsonFromArtifactZip(input, expectedFile) {
  if (typeof expectedFile !== 'string' || !/^[a-z0-9-]{1,80}\.json$/.test(expectedFile)) {
    throw new Error('artifact filename is invalid');
  }
  const zip = Buffer.from(input);
  if (zip.length < 22 || zip.length > 128 * 1024) throw new Error('artifact archive size is invalid');
  let eocd = -1;
  for (let offset = zip.length - 22; offset >= Math.max(0, zip.length - 65557); offset -= 1) {
    if (u32(zip, offset) === 0x06054b50) { eocd = offset; break; }
  }
  if (eocd < 0 || u16(zip, eocd + 4) !== 0 || u16(zip, eocd + 6) !== 0
      || u16(zip, eocd + 8) !== 1 || u16(zip, eocd + 10) !== 1
      || u16(zip, eocd + 20) !== zip.length - eocd - 22) throw new Error('artifact must contain exactly one entry');
  const centralSize = u32(zip, eocd + 12), centralOffset = u32(zip, eocd + 16);
  if (centralOffset + centralSize !== eocd || u32(zip, centralOffset) !== 0x02014b50 || centralSize < 46) {
    throw new Error('artifact central directory is invalid');
  }
  const flags = u16(zip, centralOffset + 8), method = u16(zip, centralOffset + 10);
  const expectedCrc = u32(zip, centralOffset + 16), compressedSize = u32(zip, centralOffset + 20);
  const uncompressedSize = u32(zip, centralOffset + 24), nameLength = u16(zip, centralOffset + 28);
  const extraLength = u16(zip, centralOffset + 30), commentLength = u16(zip, centralOffset + 32);
  const external = u32(zip, centralOffset + 38), localOffset = u32(zip, centralOffset + 42);
  if (centralSize !== 46 + nameLength + extraLength + commentLength || (flags & ~0x808) !== 0
      || ![0, 8].includes(method) || uncompressedSize > MAX_RECEIPT_BYTES || compressedSize > 64 * 1024) {
    throw new Error('artifact entry is invalid');
  }
  const name = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true })
    .decode(zip.subarray(centralOffset + 46, centralOffset + 46 + nameLength));
  const unixType = (external >>> 16) & 0o170000;
  if (name !== expectedFile || name.includes('/') || (external & 0x10) !== 0
      || (unixType !== 0 && unixType !== 0o100000)) {
    throw new Error('artifact entry is not the receipt regular file');
  }
  const usesDescriptor = (flags & 0x8) !== 0;
  const localCrc = u32(zip, localOffset + 14), localCompressedSize = u32(zip, localOffset + 18);
  const localUncompressedSize = u32(zip, localOffset + 22);
  if (localOffset !== 0 || localOffset + 30 > centralOffset || u32(zip, localOffset) !== 0x04034b50
      || u16(zip, localOffset + 6) !== flags || u16(zip, localOffset + 8) !== method
      || (usesDescriptor
        ? !((localCrc === 0 && localCompressedSize === 0 && localUncompressedSize === 0)
          || (localCrc === expectedCrc && localCompressedSize === compressedSize
            && localUncompressedSize === uncompressedSize))
        : localCrc !== expectedCrc || localCompressedSize !== compressedSize
          || localUncompressedSize !== uncompressedSize)) throw new Error('artifact local entry is invalid');
  const localNameLength = u16(zip, localOffset + 26), localExtraLength = u16(zip, localOffset + 28);
  const localName = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true })
    .decode(zip.subarray(localOffset + 30, localOffset + 30 + localNameLength));
  const dataStart = localOffset + 30 + localNameLength + localExtraLength;
  const dataEnd = dataStart + compressedSize;
  if (localName !== name || dataEnd > centralOffset) throw new Error('artifact entry bounds are invalid');
  if (usesDescriptor) {
    const descriptorSize = centralOffset - dataEnd;
    const hasSignature = descriptorSize === 16 && u32(zip, dataEnd) === 0x08074b50;
    const descriptorOffset = dataEnd + (hasSignature ? 4 : 0);
    if (![12, 16].includes(descriptorSize) || (!hasSignature && descriptorSize !== 12)
        || u32(zip, descriptorOffset) !== expectedCrc
        || u32(zip, descriptorOffset + 4) !== compressedSize
        || u32(zip, descriptorOffset + 8) !== uncompressedSize) {
      throw new Error('artifact data descriptor is invalid');
    }
  } else if (dataEnd !== centralOffset) {
    throw new Error('artifact entry bounds are invalid');
  }
  const compressed = zip.subarray(dataStart, dataStart + compressedSize);
  const raw = method === 0 ? compressed : inflateRawSync(compressed, { maxOutputLength: MAX_RECEIPT_BYTES + 1 });
  if (raw.length !== uncompressedSize || crc32(raw) !== expectedCrc || raw.length > MAX_RECEIPT_BYTES) {
    throw new Error('artifact receipt checksum is invalid');
  }
  const text = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(raw);
  const parsed = JSON.parse(text);
  if (text !== `${canonicalJson(parsed)}\n`) throw new Error('receipt JSON is not canonical');
  return parsed;
}

class Fallback extends Error {
  constructor(reason) { super(reason); this.reason = reason; }
}
const fallback = (reason) => { throw new Fallback(reason); };

export function completeBoundedPage(page, collectionKey, reason) {
  const collection = plainObject(page) ? page[collectionKey] : null;
  if (!Array.isArray(collection) || !Number.isSafeInteger(page.total_count)
      || page.total_count < 0 || page.total_count > 100 || page.total_count !== collection.length) {
    fallback(reason);
  }
  return collection;
}

function exactOne(items, missing, ambiguous) {
  if (items.length === 0) fallback(missing);
  if (items.length !== 1) fallback(ambiguous);
  return items[0];
}

function validatePush(event, actual) {
  // The actual parent proves a single-commit update. Webhook push payloads do
  // not guarantee the size/distinct_size counters exposed by the Events API.
  if (event.ref !== 'refs/heads/develop' || event.created !== false || event.deleted !== false
      || event.forced !== false || event.after !== actual.sha || event.before !== actual.parents[0]
      || actual.parents.length !== 1) {
    fallback(event.ref === 'refs/heads/develop' && actual.parents.length !== 1 ? 'fallback_non_squash' : 'fallback_event_shape');
  }
}

function workflowPath(path) { return typeof path === 'string' ? path.split('@', 1)[0] : ''; }

export function validateExactEvidence({ laneName, event, actual, pr, run: workflowRun, receipt, workflowCommit, testedCommit, currentControlDigest, currentPlanDigest, now }) {
  const lane = LANES[laneName];
  if (!lane) fallback('fallback_unknown');
  validatePush(event, actual);
  const repository = event.repository?.full_name;
  if (!plainObject(pr) || pr.state !== 'closed' || pr.merged !== true || pr.base?.ref !== 'develop'
      || pr.base?.sha !== event.before || pr.merge_commit_sha !== event.after
      || pr.head?.repo?.full_name !== repository || pr.head?.sha === undefined) fallback('fallback_base');
  if (workflowRun.event !== 'pull_request' || workflowPath(workflowRun.path) !== lane.workflowPath
      || String(workflowRun.id) !== receipt.runId || workflowRun.head_repository?.full_name !== repository
      || workflowRun.head_sha !== pr.head.sha) fallback('fallback_run_missing');
  if (Number(workflowRun.run_attempt) !== 1 || receipt.runAttempt !== '1') fallback('fallback_attempt');
  if (workflowRun.status !== 'completed' || workflowRun.conclusion !== 'success') fallback('fallback_run_not_success');
  const mergedAt = Date.parse(pr.merged_at), startedAt = Date.parse(workflowRun.run_started_at || workflowRun.created_at);
  const completedAt = Date.parse(workflowRun.updated_at);
  if (![mergedAt, startedAt, completedAt].every(Number.isFinite) || startedAt < mergedAt - 24 * 3600_000
      || startedAt > mergedAt || completedAt > mergedAt || mergedAt > now) fallback('fallback_run_not_success');
  const expectedWorkflowRef = `${repository}/${lane.workflowPath}@refs/pull/${pr.number}/merge`;
  if (receipt.repository !== repository || receipt.headRepository !== repository
      || receipt.pullRequestNumber !== String(pr.number) || receipt.baseSha !== event.before
      || receipt.headSha !== pr.head.sha || receipt.workflowPath !== lane.workflowPath
      || receipt.workflowRef !== expectedWorkflowRef || receipt.workflowBlob !== actual.workflowBlob
      || !workflowCommit || workflowCommit.sha !== receipt.workflowSha
      || workflowCommit.tree?.sha !== receipt.testedTree
      || JSON.stringify((workflowCommit.parents || []).map(({ sha }) => sha)) !== JSON.stringify([event.before, pr.head.sha])) {
    fallback('fallback_receipt');
  }
  if (actual.tree !== receipt.testedTree) fallback('fallback_tree');
  if (lane.candidateKind === 'pr-head') {
    if (receipt.testedCommit !== pr.head.sha) fallback('fallback_tree');
  } else if (receipt.workflowSha !== receipt.testedCommit
      || !testedCommit || testedCommit.sha !== receipt.testedCommit
      || testedCommit.tree?.sha !== receipt.testedTree
      || JSON.stringify((testedCommit.parents || []).map(({ sha }) => sha)) !== JSON.stringify([event.before, pr.head.sha])
      || JSON.stringify(receipt.testedParents) !== JSON.stringify([event.before, pr.head.sha])) fallback('fallback_tree');
  if (receipt.controlDigest !== currentControlDigest) fallback('fallback_control_changed');
  if (lane.plan && receipt.heavyPlanDigest !== currentPlanDigest) fallback('fallback_plan');
  return 'reuse_exact';
}

export async function githubRequest(path, token, { binary = false, fetchImpl = fetch, timeoutMs = 10_000 } = {}) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const response = await fetchImpl(path.startsWith('https://') ? path : `https://api.github.com${path}`, {
      headers: {
        accept: 'application/vnd.github+json',
        authorization: `Bearer ${token}`,
        'user-agent': 'pinpop-post-merge-validation-v1',
        'x-github-api-version': '2022-11-28',
      },
      redirect: 'follow', signal: controller.signal,
    });
    if (!response.ok) throw new Error(`GitHub API status ${response.status}`);
    return binary ? Buffer.from(await response.arrayBuffer()) : await response.json();
  } finally { clearTimeout(timeout); }
}

export async function resolveDecision(laneName, planDigestPath, options = {}) {
  const lane = LANES[laneName];
  if (!lane) throw new Error('unknown validation lane');
  const cwd = options.cwd || process.cwd();
  const env = options.env || process.env;
  const observation = options.observation || emptyObservation(laneName, env);
  const clock = options.clock || Date.now;
  const event = options.event || readEvent();
  const repository = env.GITHUB_REPOSITORY;
  const token = env.GITHUB_TOKEN;
  const request = options.request || githubRequest;
  if (!REPOSITORY.test(repository || '') || !token) throw new Error('GitHub decision context is missing');
  const actualSha = options.actual?.sha || git(['rev-parse', '--verify', 'HEAD^{commit}'], cwd);
  const actual = options.actual || {
    sha: actualSha,
    tree: git(['show', '-s', '--format=%T', actualSha], cwd),
    parents: git(['show', '-s', '--format=%P', actualSha], cwd).split(' ').filter(Boolean),
    workflowBlob: gitObject(actualSha, lane.workflowPath, 'blob', cwd).oid,
  };
  observation.beforeSha = boundedShaIdentity(event.before);
  observation.afterSha = boundedShaIdentity(actual.sha);
  observation.treeSha = boundedShaIdentity(actual.tree);
  validatePush(event, actual);
  const changed = options.controlChanged === undefined
    ? controlChanged(event.before, actualSha, laneName, cwd) : options.controlChanged;
  if (changed) fallback('fallback_control_changed');
  let prs;
  try { prs = await request(`/repos/${repository}/commits/${actualSha}/pulls?per_page=100`, token); }
  catch { fallback('fallback_api'); }
  if (!Array.isArray(prs) || prs.length >= 100) fallback('fallback_ambiguous_pr');
  const prSummary = exactOne(prs, 'fallback_no_pr', 'fallback_ambiguous_pr');
  observation.prNumber = boundedDecimalIdentity(prSummary.number);
  let pr;
  try { pr = await request(`/repos/${repository}/pulls/${prSummary.number}`, token); }
  catch { fallback('fallback_api'); }
  observation.headSha = boundedShaIdentity(pr.head?.sha);
  if (pr.head?.repo?.full_name !== repository || pr.base?.ref !== 'develop') fallback('fallback_base');
  let runsPage;
  try {
    const path = encodeURIComponent(lane.workflowPath);
    runsPage = await request(`/repos/${repository}/actions/workflows/${path}/runs?event=pull_request&head_sha=${pr.head.sha}&per_page=100`, token);
  } catch { fallback('fallback_api'); }
  const workflowRuns = completeBoundedPage(runsPage, 'workflow_runs', 'fallback_run_ambiguous');
  const matchingRuns = workflowRuns.filter((runEntry) => workflowPath(runEntry.path) === lane.workflowPath
    && runEntry.event === 'pull_request' && runEntry.head_sha === pr.head.sha
    && runEntry.head_repository?.full_name === repository);
  const workflowRun = exactOne(matchingRuns, 'fallback_run_missing', 'fallback_run_ambiguous');
  observation.runId = boundedDecimalIdentity(workflowRun.id);
  if (Number(workflowRun.run_attempt) !== 1) fallback('fallback_attempt');
  if (workflowRun.status !== 'completed' || workflowRun.conclusion !== 'success') fallback('fallback_run_not_success');
  let jobsPage;
  try {
    jobsPage = await request(`/repos/${repository}/actions/runs/${workflowRun.id}/jobs?filter=latest&per_page=100`, token);
  } catch { fallback('fallback_api'); }
  const workflowJobs = completeBoundedPage(jobsPage, 'jobs', 'fallback_run_ambiguous');
  const workflowJob = exactOne(workflowJobs.filter((entry) => entry.name === lane.jobName),
    'fallback_run_missing', 'fallback_run_ambiguous');
  observeRun(observation, workflowRun, workflowJob);
  if (Number(workflowJob.run_attempt) !== 1) fallback('fallback_attempt');
  if (workflowJob.status !== 'completed' || workflowJob.conclusion !== 'success') fallback('fallback_run_not_success');
  const artifactStartedAt = clockTick(clock);
  let receipt;
  try {
    let artifactsPage;
    try { artifactsPage = await request(`/repos/${repository}/actions/runs/${workflowRun.id}/artifacts?per_page=100`, token); }
    catch { fallback('fallback_api'); }
    const artifacts = completeBoundedPage(artifactsPage, 'artifacts', 'fallback_artifact');
    const artifactName = `pinpop-ci-validation-${laneName}-${workflowRun.id}-1`;
    const artifact = exactOne(artifacts.filter((entry) => entry.name === artifactName && entry.expired === false), 'fallback_artifact', 'fallback_artifact');
    let archive;
    try {
      archive = await request(artifact.archive_download_url, token, { binary: true });
      receipt = receiptFromArtifactZip(archive, laneName);
    } catch { fallback('fallback_receipt'); }
  } finally {
    observation.artifactMs = elapsedMs(artifactStartedAt, clockTick(clock));
  }
  if (receipt.runId !== String(workflowRun.id)) fallback('fallback_receipt');
  let workflowCommit;
  try { workflowCommit = await request(`/repos/${repository}/git/commits/${receipt.workflowSha}`, token); }
  catch { fallback('fallback_receipt'); }
  let testedCommit = null;
  if (lane.candidateKind === 'synthetic-merge') {
    try {
      testedCommit = receipt.testedCommit === receipt.workflowSha
        ? workflowCommit : await request(`/repos/${repository}/git/commits/${receipt.testedCommit}`, token);
    }
    catch { fallback('fallback_tree'); }
  }
  const currentControlDigest = options.currentControlDigest
    || controlDigest(actualSha, laneName, cwd);
  const currentPlanDigest = lane.plan
    ? options.currentPlanDigest || readCanonicalDigest(planDigestPath, 'Harness plan digest') : null;
  return {
    decision: validateExactEvidence({
      laneName, event, actual, pr, run: workflowRun, receipt, workflowCommit, testedCommit,
      currentControlDigest, currentPlanDigest, now: options.now ?? Date.now(),
    }),
    reason: 'reuse_exact', runId: String(workflowRun.id), prNumber: String(pr.number),
  };
}

function writeDecision(result, outputPath, env = process.env) {
  const bounded = {
    activeMs: Number.isSafeInteger(result.activeMs) && result.activeMs >= 0 ? result.activeMs : null,
    afterSha: boundedShaIdentity(result.afterSha),
    artifactMs: Number.isSafeInteger(result.artifactMs) && result.artifactMs >= 0 ? result.artifactMs : null,
    beforeSha: boundedShaIdentity(result.beforeSha),
    decision: result.decision,
    developRunId: boundedDecimalIdentity(result.developRunId),
    gateMs: Number.isSafeInteger(result.gateMs) && result.gateMs >= 0 ? result.gateMs : null,
    headSha: boundedShaIdentity(result.headSha),
    jobId: boundedDecimalIdentity(result.jobId),
    lane: Object.hasOwn(LANES, result.lane) ? result.lane : 'unknown',
    prNumber: boundedDecimalIdentity(result.prNumber),
    queueMs: Number.isSafeInteger(result.queueMs) && result.queueMs >= 0 ? result.queueMs : null,
    reason: result.reason,
    runId: boundedDecimalIdentity(result.runId),
    treeSha: boundedShaIdentity(result.treeSha),
    wallMs: Number.isSafeInteger(result.wallMs) && result.wallMs >= 0 ? result.wallMs : null,
  };
  writeFileSync(safeOutput(outputPath), `${canonicalJson(bounded)}\n`, { mode: 0o600, flag: 'wx' });
  if (env.GITHUB_OUTPUT) {
    appendFileSync(env.GITHUB_OUTPUT, `decision=${bounded.decision}\nreason=${bounded.reason}\n`);
  }
  if (env.GITHUB_STEP_SUMMARY) {
    appendFileSync(env.GITHUB_STEP_SUMMARY, `Post-merge validation: \`${canonicalJson(bounded)}\`\n`);
  }
  process.stdout.write(`post-merge validation lane=${bounded.lane} decision=${bounded.decision} reason=${bounded.reason}\n`);
  return bounded;
}

export async function resolveAndWriteDecision(laneName, outputPath, planDigestPath, options = {}) {
  const env = options.env || process.env;
  const observation = emptyObservation(laneName, env);
  const clock = options.clock || Date.now;
  const gateStartedAt = clockTick(clock);
  let result;
  try { result = await resolveDecision(laneName, planDigestPath, { ...options, env, observation, clock }); }
  catch (cause) {
    const reason = cause instanceof Fallback && FALLBACKS.has(cause.reason) ? cause.reason : 'fallback_unknown';
    result = { decision: reason, reason };
  } finally {
    observation.gateMs = elapsedMs(gateStartedAt, clockTick(clock));
  }
  return writeDecision({ ...observation, ...result, lane: laneName }, outputPath, env);
}

async function main(argv) {
  const [command, ...args] = argv;
  if (command === 'plan-digest' && args.length === 9) {
    const [tmpDir, outputPath, mode, breadth, profileFile, repository, backendAggregate, sharedExports, sharedSubsumed] = args;
    const digest = await planDigestFromPreparation(tmpDir, {
      mode, breadth, profileFile, repository, backendAggregate, sharedExports, sharedSubsumed,
    });
    writeFileSync(safeOutput(outputPath), `${digest}\n`, { mode: 0o600, flag: 'wx' });
    return;
  }
  if (command === 'produce' && (args.length === 2 || args.length === 3)) {
    const [laneName, outputPath, planDigestPath] = args;
    const receipt = createReceipt(laneName, { planDigestPath });
    const raw = `${canonicalJson(receipt)}\n`;
    if (Buffer.byteLength(raw) > MAX_RECEIPT_BYTES) throw new Error('receipt exceeds size limit');
    writeFileSync(safeOutput(outputPath), raw, { mode: 0o600, flag: 'wx' });
    return;
  }
  if (command === 'resolve' && (args.length === 2 || args.length === 3)) {
    const [laneName, outputPath, planDigestPath] = args;
    await resolveAndWriteDecision(laneName, outputPath, planDigestPath);
    return;
  }
  throw new Error('usage: post-merge-validation.mjs plan-digest|produce|resolve ...');
}

if (process.argv[1] && process.argv[1] !== '-' && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2)).catch(() => {
    console.error('error: post-merge validation command failed');
    process.exit(1);
  });
}
