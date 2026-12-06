#!/usr/bin/env bash

run_post_merge_validation_contract() {
  node --input-type=module - "$ROOT_DIR" "$TMP_DIR" <<'JS'
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { deflateRawSync } from 'node:zlib';
import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const root = process.argv[2];
const temp = process.argv[3];
const validation = await import(pathToFileURL(`${root}/scripts/harness/post-merge-validation.mjs`));
const {
  RECEIPT_FILE, canonicalJson, completeBoundedPage, githubRequest, receiptFromArtifactZip,
  receiptBaseSha, resolveAndWriteDecision, resolveDecision, validateExactEvidence, validateReceipt,
} = validation;

const before = '1'.repeat(40), head = '2'.repeat(40), after = '3'.repeat(40);
const tree = '4'.repeat(40), tested = '5'.repeat(40), workflowBlob = '6'.repeat(40);
const workflowSha = '7'.repeat(40), controlDigest = '8'.repeat(64), planDigest = '9'.repeat(64);
const advancedBase = 'a'.repeat(40);
assert.equal(receiptBaseSha('harness', before, [advancedBase]), before);
assert.equal(receiptBaseSha('container', before, [advancedBase, head]), advancedBase);
assert.equal(receiptBaseSha('postgresql', before, [advancedBase, head]), advancedBase);
assert.throws(() => receiptBaseSha('container', before, [head]), /base identity/);
const receipt = {
  schema: 'pinpop-ci-validation-receipt-v1', repository: 'sample-owner/sample-app', lane: 'harness',
  workflowPath: '.github/workflows/harness-check.yml',
  workflowRef: 'sample-owner/sample-app/.github/workflows/harness-check.yml@refs/pull/42/merge',
  workflowSha, workflowBlob, runId: '123456789012345', runAttempt: '1', runEvent: 'pull_request',
  pullRequestNumber: '42', baseRef: 'develop', baseSha: before, headSha: head,
  headRepository: 'sample-owner/sample-app', candidateKind: 'pr-head', testedCommit: head,
  testedTree: tree, testedParents: [before], receiptVersion: '1',
  controlVersion: 'pinpop-ci-validation-control-v1', controlDigest,
  toolchain: { docker: null, java: 'openjdk 21.0.8 2025-07-15 LTS', node: 'v22.13.0', pnpm: '11.10.0' },
  heavyPlanDigest: planDigest,
};
assert.equal(validateReceipt(receipt, 'harness'), receipt);
assert.throws(() => validateReceipt({ ...receipt, testedParents: [[before]] }), /candidate identity/);
for (const key of Object.keys(receipt).filter((key) => !['testedParents', 'toolchain', 'heavyPlanDigest'].includes(key))) {
  for (const value of [[receipt[key]], 1, null, {}]) {
    assert.throws(() => validateReceipt({ ...receipt, [key]: value }), /receipt/);
  }
}
assert.throws(() => validateReceipt({ ...receipt, heavyPlanDigest: [planDigest] }), /plan digest/);
assert.equal(canonicalJson({ z: 1, a: { y: true, b: null } }), '{"a":{"b":null,"y":true},"z":1}');
assert.throws(() => validateReceipt({ ...receipt, extra: true }), /key set/);
assert.throws(() => validateReceipt({ ...receipt, runId: '9007199254740993.0' }), /run identity/);
assert.throws(() => validateReceipt({ ...receipt, heavyPlanDigest: null }), /plan digest/);
assert.deepEqual(completeBoundedPage({ total_count: 1, workflow_runs: [{ id: 1 }] },
  'workflow_runs', 'fallback_page'), [{ id: 1 }]);
for (const page of [
  { workflow_runs: [] },
  { total_count: '0', workflow_runs: [] },
  { total_count: -1, workflow_runs: [] },
  { total_count: 101, workflow_runs: [] },
  { total_count: 2, workflow_runs: [{ id: 1 }] },
]) assert.throws(() => completeBoundedPage(page, 'workflow_runs', 'fallback_page'), /fallback_page/);
assert.throws(() => completeBoundedPage({ total_count: 1, artifacts: [] },
  'artifacts', 'fallback_artifact'), /fallback_artifact/);

function crc32(bytes) {
  let crc = 0xffffffff;
  for (const byte of bytes) {
    crc ^= byte;
    for (let bit = 0; bit < 8; bit += 1) crc = (crc >>> 1) ^ ((crc & 1) ? 0xedb88320 : 0);
  }
  return (crc ^ 0xffffffff) >>> 0;
}
function zipOne(text, { dataDescriptor = false, external = 0o100644 << 16, madeBy = 0x31e, file = RECEIPT_FILE } = {}) {
  const name = Buffer.from(file), raw = Buffer.from(text), compressed = deflateRawSync(raw);
  const local = Buffer.alloc(30);
  const flags = dataDescriptor ? 0x808 : 0x800;
  local.writeUInt32LE(0x04034b50, 0); local.writeUInt16LE(20, 4); local.writeUInt16LE(flags, 6);
  local.writeUInt16LE(8, 8); local.writeUInt32LE(crc32(raw), 14);
  local.writeUInt32LE(compressed.length, 18); local.writeUInt32LE(raw.length, 22); local.writeUInt16LE(name.length, 26);
  const descriptor = dataDescriptor ? Buffer.alloc(16) : Buffer.alloc(0);
  if (dataDescriptor) {
    local.writeUInt32LE(0, 14); local.writeUInt32LE(0, 18); local.writeUInt32LE(0, 22);
    descriptor.writeUInt32LE(0x08074b50, 0); descriptor.writeUInt32LE(crc32(raw), 4);
    descriptor.writeUInt32LE(compressed.length, 8); descriptor.writeUInt32LE(raw.length, 12);
  }
  const central = Buffer.alloc(46);
  central.writeUInt32LE(0x02014b50, 0); central.writeUInt16LE(madeBy, 4); central.writeUInt16LE(20, 6);
  central.writeUInt16LE(flags, 8); central.writeUInt16LE(8, 10); central.writeUInt32LE(crc32(raw), 16);
  central.writeUInt32LE(compressed.length, 20); central.writeUInt32LE(raw.length, 24);
  central.writeUInt16LE(name.length, 28); central.writeUInt32LE(external >>> 0, 38);
  const offset = local.length + name.length + compressed.length + descriptor.length;
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0); eocd.writeUInt16LE(1, 8); eocd.writeUInt16LE(1, 10);
  eocd.writeUInt32LE(central.length + name.length, 12); eocd.writeUInt32LE(offset, 16);
  return Buffer.concat([local, name, compressed, descriptor, central, name, eocd]);
}
const canonicalReceipt = `${canonicalJson(receipt)}\n`;
assert.deepEqual(receiptFromArtifactZip(zipOne(canonicalReceipt), 'harness'), receipt);
for (const key of Object.keys(receipt).filter((key) => !['testedParents', 'toolchain', 'heavyPlanDigest'].includes(key))) {
  for (const value of [[receipt[key]], 1]) {
    assert.throws(() => receiptFromArtifactZip(zipOne(`${canonicalJson({
      ...receipt, [key]: value,
    })}\n`), 'harness'), /receipt/);
  }
}
assert.throws(() => receiptFromArtifactZip(zipOne(`${canonicalJson({
  ...receipt, heavyPlanDigest: [planDigest],
})}\n`), 'harness'), /plan digest/);
assert.throws(() => receiptFromArtifactZip(zipOne(`${canonicalJson({
  ...receipt, testedParents: [[before]],
})}\n`), 'harness'), /candidate identity/);
assert.deepEqual(receiptFromArtifactZip(zipOne(canonicalReceipt, { dataDescriptor: true }), 'harness'), receipt);
assert.throws(() => receiptFromArtifactZip(zipOne(canonicalJson(receipt)), 'harness'), /canonical/);
assert.throws(() => receiptFromArtifactZip(zipOne(canonicalReceipt, { external: 0o120777 << 16 }), 'harness'), /regular file/);
for (const external of [0, 0x20]) {
  assert.deepEqual(receiptFromArtifactZip(zipOne(canonicalReceipt, { external, madeBy: 20 }), 'harness'), receipt);
}
for (const external of [0x10, 0x30]) {
  assert.throws(() => receiptFromArtifactZip(zipOne(canonicalReceipt, { external, madeBy: 20 }), 'harness'), /regular file/);
}
assert.throws(() => receiptFromArtifactZip(zipOne(canonicalReceipt, {
  external: (0o100644 << 16) | 0x10,
}), 'harness'), /regular file/);
const extraEntry = zipOne(canonicalReceipt);
extraEntry.writeUInt16LE(2, extraEntry.length - 14);
assert.throws(() => receiptFromArtifactZip(extraEntry, 'harness'), /exactly one/);
const hiddenPayload = Buffer.from('PK\u0003\u0004hidden-local-entry');
const hiddenSuffixSource = zipOne(canonicalReceipt);
const suffixCentralOffset = hiddenSuffixSource.readUInt32LE(hiddenSuffixSource.length - 6);
const hiddenSuffix = Buffer.concat([
  hiddenSuffixSource.subarray(0, suffixCentralOffset),
  hiddenPayload,
  hiddenSuffixSource.subarray(suffixCentralOffset),
]);
hiddenSuffix.writeUInt32LE(suffixCentralOffset + hiddenPayload.length, hiddenSuffix.length - 6);
assert.throws(() => receiptFromArtifactZip(hiddenSuffix, 'harness'), /bounds/);
const hiddenPrefixSource = zipOne(canonicalReceipt);
const prefixCentralOffset = hiddenPrefixSource.readUInt32LE(hiddenPrefixSource.length - 6);
const hiddenPrefix = Buffer.concat([hiddenPayload, hiddenPrefixSource]);
hiddenPrefix.writeUInt32LE(hiddenPayload.length, hiddenPayload.length + prefixCentralOffset + 42);
hiddenPrefix.writeUInt32LE(hiddenPayload.length + prefixCentralOffset, hiddenPrefix.length - 6);
assert.throws(() => receiptFromArtifactZip(hiddenPrefix, 'harness'), /local entry/);

const event = {
  ref: 'refs/heads/develop', created: false, deleted: false, forced: false,
  before, after, repository: { full_name: 'sample-owner/sample-app' },
};
const actual = { sha: after, tree, parents: [before], workflowBlob };
const pr = {
  number: 42, state: 'closed', merged: true, merged_at: '2026-09-28T12:00:00Z',
  merge_commit_sha: after, base: { ref: 'develop', sha: before },
  head: { sha: head, repo: { full_name: 'sample-owner/sample-app' } },
};
const run = {
  id: Number(receipt.runId), event: 'pull_request', path: '.github/workflows/harness-check.yml',
  run_attempt: 1, status: 'completed', conclusion: 'success',
  created_at: '2026-09-28T10:59:30Z', run_started_at: '2026-09-28T11:00:00Z',
  updated_at: '2026-09-28T11:30:00Z',
  head_sha: head, head_repository: { full_name: 'sample-owner/sample-app' },
};
const job = {
  id: 98765432101234, name: 'harness', run_attempt: 1, status: 'completed', conclusion: 'success',
  started_at: '2026-09-28T11:05:00Z', completed_at: '2026-09-28T11:25:00Z',
};
const workflowCommit = { sha: workflowSha, tree: { sha: tree }, parents: [{ sha: before }, { sha: head }] };
const evidence = { laneName: 'harness', event, actual, pr, run, receipt, workflowCommit, testedCommit: null,
  currentControlDigest: controlDigest, currentPlanDigest: planDigest, now: Date.parse('2026-09-28T12:01:00Z') };
assert.equal(validateExactEvidence(evidence), 'reuse_exact');
for (const [patch, reason] of [
  [{ event: { ...event, forced: true } }, 'fallback_event_shape'],
  [{ pr: { ...pr, base: { ref: 'main', sha: before } } }, 'fallback_base'],
  [{ run: { ...run, run_attempt: 2 } }, 'fallback_attempt'],
  [{ run: { ...run, conclusion: 'failure' } }, 'fallback_run_not_success'],
  [{ receipt: { ...receipt, workflowRef: 'sample-owner/sample-app/.github/workflows/harness-check.yml@refs/pull/41/merge' } }, 'fallback_receipt'],
  [{ receipt: { ...receipt, workflowSha: 'a'.repeat(40) } }, 'fallback_receipt'],
  [{ workflowCommit: { ...workflowCommit, parents: [...workflowCommit.parents].reverse() } }, 'fallback_receipt'],
  [{ actual: { ...actual, tree: 'a'.repeat(40) } }, 'fallback_tree'],
  [{ currentControlDigest: 'a'.repeat(64) }, 'fallback_control_changed'],
  [{ currentPlanDigest: 'b'.repeat(64) }, 'fallback_plan'],
]) assert.throws(() => validateExactEvidence({ ...evidence, ...patch }), new RegExp(reason));

const containerReceipt = {
  ...receipt, lane: 'container', workflowPath: '.github/workflows/container-smoke.yml',
  workflowRef: 'sample-owner/sample-app/.github/workflows/container-smoke.yml@refs/pull/42/merge',
  workflowSha: tested, candidateKind: 'synthetic-merge', testedCommit: tested, testedParents: [before, head],
  toolchain: { docker: '27.1.0/27.1.0', java: null, node: 'v22.13.0', pnpm: null },
  heavyPlanDigest: null,
};
const containerActual = { ...actual, workflowBlob };
const containerRun = { ...run, path: '.github/workflows/container-smoke.yml' };
const testedCommit = { sha: tested, tree: { sha: tree }, parents: [{ sha: before }, { sha: head }] };
assert.equal(validateExactEvidence({ ...evidence, laneName: 'container', actual: containerActual,
  run: containerRun, receipt: containerReceipt, workflowCommit: testedCommit,
  testedCommit, currentPlanDigest: null }), 'reuse_exact');
assert.throws(() => validateExactEvidence({ ...evidence, laneName: 'container', actual: containerActual,
  run: containerRun, receipt: containerReceipt, workflowCommit: testedCommit,
  testedCommit: { ...testedCommit, parents: [...testedCommit.parents].reverse() },
  currentPlanDigest: null }), /fallback_tree/);

const advancedContainerReceipt = {
  ...containerReceipt, baseSha: advancedBase, testedParents: [advancedBase, head],
};
const advancedContainerCommit = {
  ...testedCommit, parents: [{ sha: advancedBase }, { sha: head }],
};
assert.equal(validateExactEvidence({
  ...evidence,
  laneName: 'container',
  event: { ...event, before: advancedBase },
  actual: { ...containerActual, parents: [advancedBase] },
  pr: { ...pr, base: { ref: 'develop', sha: advancedBase } },
  run: containerRun,
  receipt: advancedContainerReceipt,
  workflowCommit: advancedContainerCommit,
  testedCommit: advancedContainerCommit,
  currentPlanDigest: null,
}), 'reuse_exact');

function assertRequestOptions(options) {
  assert.deepEqual(options.headers, {
    accept: 'application/vnd.github+json',
    authorization: 'Bearer fixture-token',
    'user-agent': 'pinpop-post-merge-validation-v1',
    'x-github-api-version': '2022-11-28',
  });
  assert.equal(options.redirect, 'follow');
  assert.ok(options.signal instanceof AbortSignal);
  assert.equal(options.signal.aborted, false);
}

const decoderCalls = { json: 0, arrayBuffer: 0 };
for (const binary of [false, true]) {
  const archive = zipOne(canonicalReceipt);
  const path = binary ? 'https://api.github.com/repos/sample-owner/sample-app/actions/artifacts/1/zip' : '/fixture';
  const result = await githubRequest(path, 'fixture-token', {
    binary,
    fetchImpl: async (url, options) => {
      assert.equal(url, binary ? path : 'https://api.github.com/fixture');
      assertRequestOptions(options);
      return {
        ok: true, status: 200,
        json: async () => {
          assert.equal(binary, false, 'archive must not use the JSON decoder');
          decoderCalls.json += 1;
          return receipt;
        },
        arrayBuffer: async () => {
          assert.equal(binary, true, 'metadata must not use the binary decoder');
          decoderCalls.arrayBuffer += 1;
          return archive.buffer.slice(archive.byteOffset, archive.byteOffset + archive.byteLength);
        },
      };
    },
  });
  if (binary) {
    assert.ok(Buffer.isBuffer(result));
    assert.deepEqual(result, archive);
    assert.deepEqual(receiptFromArtifactZip(result, 'harness'), receipt);
  } else assert.deepEqual(result, receipt);
}
assert.deepEqual(decoderCalls, { json: 1, arrayBuffer: 1 });

for (const status of [403, 404, 415, 429, 500, 503]) {
  await assert.rejects(githubRequest('/fixture', 'token', {
    fetchImpl: async () => ({ ok: false, status }), timeoutMs: 50,
  }), new RegExp(`status ${status}`));
}
await assert.rejects(githubRequest('/fixture', 'token', {
  fetchImpl: async (_url, { signal }) => new Promise((_resolve, reject) => {
    signal.addEventListener('abort', () => reject(new Error('fixture timeout')), { once: true });
  }),
  timeoutMs: 1,
}), /fixture timeout/);
const stalledJsonFetch = async (_url, { signal }) => ({
  ok: true, status: 200,
  json: () => new Promise((_resolve, reject) => {
    const rejectTimeout = () => reject(new Error('fixture JSON body timeout'));
    if (signal.aborted) rejectTimeout();
    else signal.addEventListener('abort', rejectTimeout, { once: true });
  }),
});
assert.equal(await Promise.race([
  githubRequest('/fixture', 'token', { fetchImpl: stalledJsonFetch, timeoutMs: 1 })
    .then(() => 'unexpected success', (cause) => cause.message),
  new Promise((resolve) => setTimeout(() => resolve('outer watchdog expired'), 50)),
]), 'fixture JSON body timeout');

function resolverState() {
  const resolverRun = structuredClone(run);
  const resolverReceipt = structuredClone(receipt);
  const artifactName = `pinpop-ci-validation-harness-${resolverRun.id}-1`;
  return {
    prs: [{ number: pr.number }], pr: structuredClone(pr),
    runsPage: { total_count: 1, workflow_runs: [resolverRun] },
    jobsPage: { total_count: 1, jobs: [structuredClone(job)] },
    artifactsPage: { total_count: 1, artifacts: [{
      name: artifactName, expired: false, archive_download_url: 'https://artifacts.invalid/receipt.zip',
    }] },
    receipt: resolverReceipt, archive: null, workflowCommit: structuredClone(workflowCommit),
  };
}

function resolverRequest(state) {
  return async (path) => {
    if (path === `/repos/sample-owner/sample-app/commits/${after}/pulls?per_page=100`) return state.prs;
    if (path === `/repos/sample-owner/sample-app/pulls/${pr.number}`) return state.pr;
    if (path.includes('/actions/workflows/')) return state.runsPage;
    if (path === `/repos/sample-owner/sample-app/actions/runs/${run.id}/jobs?filter=latest&per_page=100`) return state.jobsPage;
    if (path === `/repos/sample-owner/sample-app/actions/runs/${run.id}/artifacts?per_page=100`) return state.artifactsPage;
    if (path === 'https://artifacts.invalid/receipt.zip') {
      return state.archive || zipOne(`${canonicalJson(state.receipt)}\n`);
    }
    if (path === `/repos/sample-owner/sample-app/git/commits/${state.receipt.workflowSha}`) {
      return state.workflowCommit;
    }
    throw new Error(`unexpected fixture request: ${path}`);
  };
}

function resolverOptions(state) {
  return {
    event: structuredClone(event), actual: structuredClone(actual),
    env: { GITHUB_REPOSITORY: 'sample-owner/sample-app', GITHUB_TOKEN: 'fixture-token' },
    request: resolverRequest(state), controlChanged: false,
    currentControlDigest: controlDigest, currentPlanDigest: planDigest,
    now: Date.parse('2026-09-28T12:01:00Z'),
  };
}

// Keep identity fixtures, but also exercise the real HTTP request/decoder boundary.
function transportRequest(state, archiveFetch) {
  const fixtureRequest = resolverRequest(state);
  return (path, token, options = {}) => githubRequest(path, token, {
    ...options,
    timeoutMs: 10,
    fetchImpl: async (url, requestOptions) => {
      assertRequestOptions(requestOptions);
      const archiveUrl = state.artifactsPage.artifacts[0].archive_download_url;
      if (url === archiveUrl && archiveFetch) return archiveFetch(url, requestOptions);
      const body = await fixtureRequest(url.startsWith('https://api.github.com')
        ? url.slice('https://api.github.com'.length) : url);
      const response = new Response(url === archiveUrl ? body : JSON.stringify(body));
      return {
        ok: response.ok, status: response.status,
        json: () => {
          assert.notEqual(url, archiveUrl, 'archive must use arrayBuffer');
          return response.json();
        },
        arrayBuffer: () => {
          assert.equal(url, archiveUrl, 'metadata must use JSON');
          return response.arrayBuffer();
        },
      };
    },
  });
}

{
  const state = resolverState(), options = resolverOptions(state);
  options.request = transportRequest(state);
  assert.deepEqual(await resolveDecision('harness', null, options), {
    decision: 'reuse_exact', reason: 'reuse_exact', runId: receipt.runId, prNumber: '42',
  });
}
for (const status of [403, 404, 415, 429, 500, 503]) {
  const state = resolverState(), options = resolverOptions(state);
  options.request = transportRequest(state, async () => ({ ok: false, status }));
  await assert.rejects(resolveDecision('harness', null, options), /fallback_receipt/);
}
for (const body of [Buffer.from('not a ZIP'), Buffer.from('{"message":"private API error"}')]) {
  const state = resolverState(), options = resolverOptions(state);
  state.archive = body;
  options.request = transportRequest(state);
  await assert.rejects(resolveDecision('harness', null, options), /fallback_receipt/);
}
{
  const state = resolverState(), options = resolverOptions(state);
  options.request = transportRequest(state, async () => ({
    ok: true, status: 200,
    arrayBuffer: async () => { throw new Error('fixture binary decoding failure'); },
  }));
  await assert.rejects(resolveDecision('harness', null, options), /fallback_receipt/);
}
{
  const state = resolverState(), options = resolverOptions(state);
  options.request = transportRequest(state, async (_url, { signal }) => ({
    ok: true, status: 200,
    arrayBuffer: () => new Promise((_resolve, reject) => {
      const rejectTimeout = () => reject(new Error('fixture binary body timeout'));
      if (signal.aborted) rejectTimeout();
      else signal.addEventListener('abort', rejectTimeout, { once: true });
    }),
  }));
  assert.match(await Promise.race([
    resolveDecision('harness', null, options).then(() => 'unexpected success', (cause) => cause.message),
    new Promise((resolve) => setTimeout(() => resolve('outer watchdog expired'), 100)),
  ]), /fallback_receipt/);
}

function fixtureClock(...ticks) {
  let offset = 0;
  return () => {
    assert.ok(offset < ticks.length, 'fixture clock exhausted');
    return ticks[offset++];
  };
}

function assertPersistedDecision(outputPath, summaryPath, expected) {
  assert.equal(readFileSync(outputPath, 'utf8'), `${canonicalJson(expected)}\n`);
  assert.equal(readFileSync(summaryPath, 'utf8'), `Post-merge validation: \`${canonicalJson(expected)}\`\n`);
}

const exactState = resolverState(), exactOptions = resolverOptions(exactState);
assert.deepEqual(await resolveDecision('harness', null, exactOptions), {
  decision: 'reuse_exact', reason: 'reuse_exact', runId: receipt.runId, prNumber: '42',
});
const exactOutput = `${temp}/post-merge-exact.json`;
const exactSummary = `${temp}/post-merge-exact-summary.md`;
const exactDecision = {
  activeMs: 1_200_000, afterSha: after, artifactMs: 50, beforeSha: before,
  decision: 'reuse_exact', developRunId: '7001', gateMs: 200, headSha: head,
  jobId: String(job.id), lane: 'harness', prNumber: '42', queueMs: 330_000, reason: 'reuse_exact',
  runId: receipt.runId, treeSha: tree, wallMs: 1_830_000,
};
assert.deepEqual(await resolveAndWriteDecision('harness', exactOutput, null, {
  ...exactOptions,
  env: { ...exactOptions.env, GITHUB_RUN_ID: '7001', GITHUB_STEP_SUMMARY: exactSummary },
  clock: fixtureClock(1_000, 1_100, 1_150, 1_200),
}), exactDecision);
assertPersistedDecision(exactOutput, exactSummary, exactDecision);

{
  const state = resolverState(), options = resolverOptions(state);
  state.artifactsPage = { total_count: 0, artifacts: [] };
  const output = `${temp}/post-merge-late-fallback.json`;
  const summary = `${temp}/post-merge-late-fallback-summary.md`;
  const expected = {
    activeMs: 1_200_000, afterSha: after, artifactMs: 50, beforeSha: before,
    decision: 'fallback_artifact', developRunId: '7002', gateMs: 200, headSha: head,
    jobId: String(job.id), lane: 'harness', prNumber: '42', queueMs: 330_000, reason: 'fallback_artifact',
    runId: receipt.runId, treeSha: tree, wallMs: 1_830_000,
  };
  assert.deepEqual(await resolveAndWriteDecision('harness', output, null, {
    ...options,
    env: { ...options.env, GITHUB_RUN_ID: '7002', GITHUB_STEP_SUMMARY: summary },
    clock: fixtureClock(2_000, 2_100, 2_150, 2_200),
  }), expected);
  assertPersistedDecision(output, summary, expected);
}

{
  const state = resolverState(), options = resolverOptions(state);
  options.event.forced = true;
  const output = `${temp}/post-merge-early-fallback.json`;
  const summary = `${temp}/post-merge-early-fallback-summary.md`;
  const expected = {
    activeMs: null, afterSha: after, artifactMs: null, beforeSha: before,
    decision: 'fallback_event_shape', developRunId: '7003', gateMs: 10, headSha: '',
    jobId: '', lane: 'harness', prNumber: '', queueMs: null, reason: 'fallback_event_shape',
    runId: '', treeSha: tree, wallMs: null,
  };
  assert.deepEqual(await resolveAndWriteDecision('harness', output, null, {
    ...options,
    env: { ...options.env, GITHUB_RUN_ID: '7003', GITHUB_STEP_SUMMARY: summary },
    clock: fixtureClock(3_000, 3_010),
  }), expected);
  assertPersistedDecision(output, summary, expected);
}

{
  const state = resolverState(), options = resolverOptions(state);
  options.request = async () => { throw new Error('private payload https://artifacts.invalid fixture-token-secret'); };
  const output = `${temp}/post-merge-redacted-fallback.json`;
  const summary = `${temp}/post-merge-redacted-fallback-summary.md`;
  await resolveAndWriteDecision('harness', output, null, {
    ...options,
    env: {
      ...options.env, GITHUB_RUN_ID: '7004', GITHUB_STEP_SUMMARY: summary,
      GITHUB_TOKEN: 'fixture-token-secret',
    },
    clock: fixtureClock(4_000, 4_010),
  });
  assert.doesNotMatch(`${readFileSync(output, 'utf8')}\n${readFileSync(summary, 'utf8')}`,
    /private payload|artifacts\.invalid|fixture-token-secret/);
}

const observedFallbacks = new Set();
async function expectResolverFallback(reason, mutate) {
  const state = resolverState(), options = resolverOptions(state);
  mutate(state, options);
  await assert.rejects(resolveDecision('harness', null, options), new RegExp(reason));
  observedFallbacks.add(reason);
}

await expectResolverFallback('fallback_event_shape', (_state, options) => { options.event.forced = true; });
for (const patch of [
  { created: true }, { deleted: true }, { forced: 'false' }, { created: undefined },
  { ref: 'refs/heads/main' }, { before: 'not-a-sha' }, { after: 'not-a-sha' },
  { after: head },
]) {
  await expectResolverFallback('fallback_event_shape', (_state, options) => {
    Object.assign(options.event, patch);
  });
}
await expectResolverFallback('fallback_event_shape', (_state, options) => {
  // A two-commit update must not borrow Events API counters to claim one commit.
  Object.assign(options.event, { size: 1, distinct_size: 1 });
  options.actual.parents = [advancedBase];
});
await expectResolverFallback('fallback_non_squash', (_state, options) => { options.actual.parents = []; });
await expectResolverFallback('fallback_non_squash', (_state, options) => { options.actual.parents.push(head); });
await expectResolverFallback('fallback_no_pr', (state) => { state.prs = []; });
await expectResolverFallback('fallback_ambiguous_pr', (state) => { state.prs.push({ number: 43 }); });
await expectResolverFallback('fallback_base', (state) => { state.pr.base.ref = 'main'; });
await expectResolverFallback('fallback_run_missing', (state) => {
  state.runsPage = { total_count: 0, workflow_runs: [] };
});
await expectResolverFallback('fallback_run_ambiguous', (state) => {
  state.runsPage.workflow_runs.push({ ...state.runsPage.workflow_runs[0], id: run.id + 1 });
  state.runsPage.total_count = 2;
});
await expectResolverFallback('fallback_run_not_success', (state) => {
  state.runsPage.workflow_runs[0].conclusion = 'failure';
});
await expectResolverFallback('fallback_attempt', (state) => { state.runsPage.workflow_runs[0].run_attempt = 2; });
await expectResolverFallback('fallback_run_missing', (state) => {
  state.jobsPage = { total_count: 0, jobs: [] };
});
await expectResolverFallback('fallback_run_ambiguous', (state) => {
  state.jobsPage.jobs.push({ ...state.jobsPage.jobs[0], id: job.id + 1 });
  state.jobsPage.total_count = 2;
});
await expectResolverFallback('fallback_run_not_success', (state) => {
  state.jobsPage.jobs[0].conclusion = 'failure';
});
await expectResolverFallback('fallback_attempt', (state) => { state.jobsPage.jobs[0].run_attempt = 2; });
await expectResolverFallback('fallback_artifact', (state) => {
  state.artifactsPage = { total_count: 0, artifacts: [] };
});
await expectResolverFallback('fallback_artifact', (state) => { state.artifactsPage.artifacts[0].expired = true; });
await expectResolverFallback('fallback_artifact', (state) => {
  state.artifactsPage.artifacts.push({ ...state.artifactsPage.artifacts[0] });
  state.artifactsPage.total_count = 2;
});
await expectResolverFallback('fallback_receipt', (state) => { state.archive = Buffer.from('not a ZIP'); });
await expectResolverFallback('fallback_receipt', (state) => { state.receipt.testedParents = [[before]]; });
await expectResolverFallback('fallback_tree', (state) => { state.receipt.testedCommit = 'a'.repeat(40); });
await expectResolverFallback('fallback_control_changed', (_state, options) => { options.controlChanged = true; });
await expectResolverFallback('fallback_plan', (_state, options) => { options.currentPlanDigest = 'b'.repeat(64); });
for (const failure of ['HTTP 403', 'HTTP 404', 'HTTP 429', 'HTTP 500', 'HTTP 503', 'timeout']) {
  await expectResolverFallback('fallback_api', (_state, options) => {
    options.request = async () => { throw new Error(failure); };
  });
}
{
  const state = resolverState(), options = resolverOptions(state);
  options.request = (path) => githubRequest(path, 'fixture-token', {
    fetchImpl: stalledJsonFetch, timeoutMs: 1,
  });
  assert.match(await Promise.race([
    resolveDecision('harness', null, options).then(() => 'unexpected success', (cause) => cause.message),
    new Promise((resolve) => setTimeout(() => resolve('outer watchdog expired'), 50)),
  ]), /fallback_api/);
  observedFallbacks.add('fallback_api');
}

const unknownOutput = `${temp}/post-merge-unknown.json`;
assert.equal((await resolveAndWriteDecision('unknown', unknownOutput, null, {
  env: { GITHUB_REPOSITORY: 'sample-owner/sample-app', GITHUB_TOKEN: 'fixture-token' },
})).decision, 'fallback_unknown');
assert.match(readFileSync(unknownOutput, 'utf8'), /"decision":"fallback_unknown"/);
observedFallbacks.add('fallback_unknown');
assert.deepEqual([...observedFallbacks].sort(), [
  'fallback_ambiguous_pr', 'fallback_api', 'fallback_artifact', 'fallback_attempt', 'fallback_base',
  'fallback_control_changed', 'fallback_event_shape', 'fallback_no_pr', 'fallback_non_squash',
  'fallback_plan', 'fallback_receipt', 'fallback_run_ambiguous', 'fallback_run_missing',
  'fallback_run_not_success', 'fallback_tree', 'fallback_unknown',
]);

const occupiedOutput = `${temp}/post-merge-occupied.json`;
writeFileSync(occupiedOutput, 'occupied\n');
await assert.rejects(resolveAndWriteDecision('harness', occupiedOutput, null, exactOptions), /already exists/);

const workflows = {
  container: readFileSync(`${root}/.github/workflows/container-smoke.yml`, 'utf8'),
  postgresql: readFileSync(`${root}/.github/workflows/postgresql-local.yml`, 'utf8'),
};
const receiptEligibility = "github.event_name == 'pull_request' && github.run_attempt == '1' && github.event.pull_request.base.ref == 'develop' && github.event.pull_request.head.repo.full_name == github.repository";
const receiptEligibilityCases = [
  [{ event: 'pull_request', attempt: '1', base: 'develop', headRepository: 'sample-owner/sample-app' }, true],
  [{ event: 'pull_request', attempt: '1', base: 'main', headRepository: 'sample-owner/sample-app' }, false],
  [{ event: 'pull_request', attempt: '1', base: 'stage', headRepository: 'sample-owner/sample-app' }, false],
  [{ event: 'pull_request', attempt: '1', base: 'develop', headRepository: 'fork/PinPop' }, false],
  [{ event: 'pull_request', attempt: '2', base: 'develop', headRepository: 'sample-owner/sample-app' }, false],
];
for (const [context, expected] of receiptEligibilityCases) {
  assert.equal(context.event === 'pull_request' && context.attempt === '1'
    && context.base === 'develop' && context.headRepository === 'sample-owner/sample-app', expected);
}
const receiptLabels = { container: 'Container', postgresql: 'PostgreSQL' };
for (const [lane, source] of Object.entries(workflows)) {
  assert.match(source, /  push:\n    branches:\n      - develop\n      - stage\n/);
  assert.match(source, /  decision:\n    if: github\.event_name == 'push' && github\.ref_name == 'develop'/);
  assert.match(source, /  decision:\n[\s\S]*?    concurrency:\n      group: pinpop-codebuild-medium\n      queue: max\n    runs-on:\n      - codebuild[^\n]+\n      - instance-size:medium/);
  assert.match(source, /      actions: read\n      contents: read\n      pull-requests: read/);
  assert.doesNotMatch(source.match(/  decision:\n[\s\S]+?\n  (?:harness|smoke|local-compose):/)[0], /aws|write|secrets\./i);
  assert.match(source, /    needs: decision\n    if: always\(\) && !cancelled\(\)/);
  assert.equal((source.match(/retention-days: 7/g) || []).length, 1, lane);
  const label = receiptLabels[lane];
  const creationEligibility = `${receiptEligibility} && steps.receipt-node.outcome == 'success'`;
  assert.ok(source.includes(`      - name: Create ${label} validation receipt\n        id: receipt\n        if: ${creationEligibility}\n        continue-on-error: true\n`), lane);
  assert.ok(source.includes(`      - name: Upload ${label} validation receipt\n        if: ${receiptEligibility} && steps.receipt.outcome == 'success'\n        continue-on-error: true\n`), lane);
  assert.equal(source.split(`        if: ${creationEligibility}\n`).length - 1, 1, lane);
  assert.equal(source.split(`        if: ${receiptEligibility} && steps.receipt.outcome == 'success'\n`).length - 1, 1, lane);
  assert.equal((source.match(/        continue-on-error: true/g) || []).length, lane === 'postgresql' ? 2 : 3, lane);
  assert.ok(source.indexOf(`produce ${lane}`) < source.search(lane === 'container'
      ? /- name: Build backend image/ : /- name: Verify V13 empty/));
  assert.doesNotMatch(source, /if:.*needs\.decision\.outputs\.decision/);
}
// Retire only Harness wiring; all shared schema/HTTP/ZIP/identity tests above
// remain as historical compatibility and Container/PostgreSQL transport guards.
const harness = readFileSync(`${root}/.github/workflows/harness-check.yml`, 'utf8');
assert.doesNotMatch(harness, /  decision:|post-merge-validation\.mjs|pinpop-ci-validation-harness/);
assert.match(harness, /  reuse:\n/);
assert.match(harness, /  pull_request:\n    branches-ignore: \[stage\]\n/);
assert.match(harness, /permissions:\n  contents: read\n/);
for (const [lane, source] of [['container', workflows.container], ['postgresql', workflows.postgresql]]) {
  const receiptNodeGuard = lane === 'postgresql' ? ''
    : "        if: github.event_name == 'pull_request' && github.run_attempt == '1'\n        continue-on-error: true\n";
  assert.ok(source.includes(`      - uses: actions/setup-node@v4\n        id: receipt-node\n${receiptNodeGuard}        with:\n          node-version-file: .nvmrc\n`), lane);
  assert.equal((source.match(/steps\.receipt-node\.outcome == 'success'/g) || []).length, 1, lane);
  const fetchDepth = lane === 'postgresql' ? 0 : 2;
  assert.match(source, new RegExp(`  (?:smoke|local-compose):[\\s\\S]+?      - uses: actions/checkout@v4\n        with:\n          fetch-depth: ${fetchDepth}\n`));
  assert.equal((source.match(/"\.nvmrc"/g) || []).length, 2);
  assert.equal((source.match(/"scripts\/harness\/post-merge-validation\.mjs"/g) || []).length, 2);
}
// New app consumer uses the same real HTTP + bounded ZIP transport without
// changing any v1 acceptance test above. Synthetic workflow tree != head tree
// and observed PR base != historical base are intentional positive fixtures.
const app = await import(pathToFileURL(`${root}/scripts/harness/ci-application-reuse.mjs`));
const appLanes = ['shared','web','native','backend'];
const appNow = Date.parse('2026-10-09T00:01:00Z');
const appActual = {sha:after,tree,parents:[before],workflowBlob};
const appEnv = {GITHUB_EVENT_NAME:'push',GITHUB_REF:'refs/heads/develop',GITHUB_RUN_ATTEMPT:'1',
  GITHUB_SHA:after,GITHUB_REPOSITORY:'sample-owner/sample-app',GITHUB_TOKEN:'fixture-token'};
const appEvent = {ref:'refs/heads/develop',created:false,deleted:false,forced:false,before,after,
  repository:{full_name:'sample-owner/sample-app'}};
const appPr = {number:42,state:'closed',merged:true,merge_commit_sha:after,merged_at:'2026-10-09T00:00:00Z',
  base:{ref:'develop',sha:'e'.repeat(40),repo:{full_name:'sample-owner/sample-app'}},
  head:{sha:head,repo:{full_name:'sample-owner/sample-app'}}};
const appRun = {id:101,path:receipt.workflowPath,event:'pull_request',head_sha:head,
  head_repository:{full_name:'sample-owner/sample-app'},run_attempt:1,status:'completed',conclusion:'success',
  run_started_at:'2026-10-08T23:00:00Z',updated_at:'2026-10-08T23:30:00Z'};
const appTested = {sha:head,tree:{sha:tree},parents:[{sha:advancedBase}]};
const appWorkflow = {sha:workflowSha,tree:{sha:'b'.repeat(40)},parents:[{sha:before},{sha:head}]};
const appHints = {shared:'true',web:'true',native:'true',backend:'true',infra:'false',digest:'a'.repeat(64)};
const appDigests = Object.fromEntries(appLanes.map(lane=>[lane,planDigest]));
const appReceipt = lane => {
  const {heavyPlanDigest,...old}=receipt;
  return {...old,schema:app.APP_RECEIPT_SCHEMA,controlVersion:app.APP_CONTROL_VERSION,lane,runId:'101',
    baseSha:advancedBase,testedParents:[advancedBase],lanePlanDigest:planDigest,
    toolchain:{...old.toolchain,java:lane==='backend'?'openjdk 21.0.8 2025-07-15 LTS':null}};
};
function appFixture(mutate=()=>{}) {
  const state={pr:structuredClone(appPr),run:structuredClone(appRun),tested:structuredClone(appTested),
    workflow:structuredClone(appWorkflow),receipts:Object.fromEntries(appLanes.map(lane=>[lane,appReceipt(lane)])),
    jobs:appLanes.map((lane,index)=>({id:501+index,run_id:101,run_attempt:1,head_sha:head,name:lane,
      status:'completed',conclusion:'success',started_at:'2026-10-08T23:01:00Z',completed_at:'2026-10-08T23:20:00Z'}))};
  mutate(state);
  const archives=new Map(), artifacts=appLanes.map((lane,index)=>{
    const bytes=zipOne(`${canonicalJson(state.receipts[lane])}\n`,{file:app.APP_RECEIPT_FILE});
    archives.set(String(901+index),bytes);
    return {id:901+index,name:`pinpop-ci-application-${lane}-101-1`,expired:false,size_in_bytes:bytes.length,
      expires_at:'2026-10-16T00:00:00Z',digest:'sha256:'+createHash('sha256').update(bytes).digest('hex'),
      workflow_run:{id:101,head_sha:head}};
  });
  const routes=new Map([
    [`/commits/${after}/pulls?per_page=100`,[{number:42}]],['/pulls/42',state.pr],
    [`/actions/workflows/${encodeURIComponent(receipt.workflowPath)}/runs?event=pull_request&head_sha=${head}&per_page=100`,{total_count:1,workflow_runs:[state.run]}],
    ['/actions/runs/101/jobs?filter=latest&per_page=100',{total_count:state.jobs.length,jobs:state.jobs}],
    ['/actions/runs/101/artifacts?per_page=100',{total_count:4,artifacts}],
    [`/git/commits/${head}`,state.tested],[`/git/commits/${workflowSha}`,state.workflow],
    [`/git/commits/${advancedBase}`,{sha:advancedBase}],
    [`/git/trees/${'b'.repeat(40)}`,{sha:'b'.repeat(40),truncated:false,tree:[{path:'.github',mode:'040000',type:'tree',sha:'c'.repeat(40)}]}],
    [`/git/trees/${'c'.repeat(40)}`,{sha:'c'.repeat(40),truncated:false,tree:[{path:'workflows',mode:'040000',type:'tree',sha:'d'.repeat(40)}]}],
    [`/git/trees/${'d'.repeat(40)}`,{sha:'d'.repeat(40),truncated:false,tree:[{path:'harness-check.yml',mode:'100644',type:'blob',sha:workflowBlob}]}],
  ]);
  for(const [artifactId,bytes] of archives)routes.set(`/actions/artifacts/${artifactId}/zip`,bytes);
  const calls=[];
  const fetchImpl=async(url,options)=>{
    assert.equal(options.headers.accept,'application/vnd.github+json');
    assert.equal(options.redirect,'follow');
    assert.equal(options.headers.authorization,'Bearer fixture-token');
    assert.ok(url.startsWith('https://api.github.com/repos/sample-owner/sample-app/'));
    const path=url.slice('https://api.github.com/repos/sample-owner/sample-app'.length);
    calls.push(path);
    assert.ok(routes.has(path),path);
    const value=routes.get(path);
    if(value instanceof Error)throw value;
    return {ok:true,status:200,json:async()=>structuredClone(value),
      arrayBuffer:async()=>{assert.ok(Buffer.isBuffer(value));return Uint8Array.from(value).buffer;}};
  };
  const options={env:appEnv,event:appEvent,actual:appActual,now:appNow,node:'v22.13.0',controlChanged:false,
    currentControlDigest:controlDigest,baseAncestor:async(base,parent)=>base===advancedBase&&parent===before,
    request:(path,token,options)=>githubRequest(path,token,{...options,fetchImpl})};
  return {options,routes,calls,state,artifacts,archives};
}
const appResolve=async(f,hints=appHints,digests=appDigests)=>app.applicationDecisions(hints,digests,f.options);
for(const lane of appLanes) {
  assert.equal(app.validateApplicationReceipt(appReceipt(lane),lane).lane,lane);
  for(const key of Object.keys(appReceipt(lane))) {
    const value=structuredClone(appReceipt(lane));delete value[key];assert.throws(()=>app.validateApplicationReceipt(value,lane));
  }
  assert.throws(()=>app.validateApplicationReceipt({...appReceipt(lane),runAttempt:'2'},lane));
  assert.throws(()=>app.validateApplicationReceipt({...appReceipt(lane),runId:101},lane));
  assert.throws(()=>app.validateApplicationReceipt({...appReceipt(lane),runId:'9007199254740993.0'},lane));
  assert.throws(()=>app.applicationReceiptFromZip(zipOne(canonicalReceipt),lane));
  assert.throws(()=>app.applicationReceiptFromZip(zipOne(`${canonicalJson(appReceipt(lane))}\n`,
    {file:app.APP_RECEIPT_FILE,external:0o120777<<16}),lane));
}
let appF=appFixture();
const wholeResult=await appResolve(appF);
assert.deepEqual(wholeResult.decisions,Object.fromEntries(appLanes.map(lane=>[lane,'reuse_exact'])));
assert.equal(wholeResult.observations.web.sourceMatch,'whole-tree');
assert.equal(appF.calls.some(path=>path.endsWith('?recursive=1')),false,'whole-tree fast path needs no inventory');
assert.equal(appF.calls.filter(path=>path==='/actions/runs/101/artifacts?per_page=100').length,1,'same-run metadata is read once');
assert.equal(appF.calls.filter(path=>path===`/git/commits/${head}`).length,1);
for(const lane of appLanes) {
  appF=appFixture();
  const result=await appResolve(appF,appHints,{...appDigests,[lane]:'f'.repeat(64)});
  for(const other of appLanes)assert.equal(result.decisions[other],other===lane?'fallback_plan':'reuse_exact');
  appF=appFixture(state=>{state.receipts[lane].testedTree='f'.repeat(40);});
  assert.equal((await appResolve(appF)).decisions[lane],'fallback_tree');
  appF=appFixture(state=>{state.jobs.find(job=>job.name===lane).conclusion='failure';});
  assert.equal((await appResolve(appF)).decisions[lane],'fallback_run_not_success');
}
for(const mutate of [
  state=>{state.run.run_attempt=2;},state=>{state.run.status='in_progress';},
  state=>{state.run.conclusion='failure';},state=>{state.run.conclusion='cancelled';},
  state=>{state.run.updated_at='2026-10-09T00:00:01Z';},
  state=>{state.run.run_started_at='2026-10-07T23:59:59Z';},
  state=>{state.pr.merge_commit_sha=head;},state=>{state.pr.head.repo.full_name='fork/PinPop';},
  state=>{state.pr.base.ref='main';},state=>{state.pr.state='open';},
  state=>{state.workflow.parents[1].sha=before;},state=>{state.tested.parents=[];},
  state=>{state.receipts.web.controlDigest='f'.repeat(64);},
  state=>{state.receipts.web.pullRequestNumber='41';},state=>{state.receipts.web.toolchain.node='v20.0.0';},
  state=>{state.jobs[1].run_id=102;},state=>{state.jobs[1].run_attempt=2;},
]) {
  const result=await appResolve(appFixture(mutate));assert.notEqual(result.decisions.web,'reuse_exact');
}
for(const key of ['created','deleted','forced']) {
  appF=appFixture();appF.options.event={...appEvent,[key]:true};
  assert.equal((await appResolve(appF)).decisions.web,'fallback_event_shape');assert.equal(appF.calls.length,0);
}
for(const environment of [{GITHUB_EVENT_NAME:'workflow_dispatch'},{GITHUB_RUN_ATTEMPT:'2'},
  {GITHUB_REF:'refs/heads/main'},{GITHUB_SHA:head}]) {
  appF=appFixture();appF.options.env={...appEnv,...environment};
  assert.equal((await appResolve(appF)).decisions.web,'fallback_event_shape');
}
appF=appFixture();appF.options.actual={...appActual,parents:[before,head]};
assert.equal((await appResolve(appF)).decisions.web,'fallback_non_squash');
appF=appFixture();appF.options.controlChanged=true;
assert.equal((await appResolve(appF)).decisions.web,'fallback_control_changed');assert.equal(appF.calls.length,0);
appF=appFixture();appF.options.baseAncestor=async()=>false;
assert.equal((await appResolve(appF)).decisions.web,'fallback_base');
for(const change of [
  f=>f.routes.set(`/commits/${after}/pulls?per_page=100`,[]),
  f=>f.routes.set(`/commits/${after}/pulls?per_page=100`,[{number:42},{number:43}]),
  f=>f.routes.get('/actions/runs/101/jobs?filter=latest&per_page=100').total_count=101,
  f=>f.routes.get('/actions/runs/101/artifacts?per_page=100').total_count=5,
  f=>f.artifacts[1].expired=true,
  f=>f.artifacts[1].expires_at='2026-10-08T00:00:00Z',
  f=>f.artifacts[1].digest='sha256:'+'f'.repeat(64),
  f=>f.artifacts[1].workflow_run.id=102,
  f=>f.artifacts[1].size_in_bytes=131073,
  f=>f.routes.set('/actions/artifacts/902/zip',Buffer.from('not a ZIP')),
  f=>f.routes.get(`/git/trees/${'d'.repeat(40)}`).tree[0].mode='120000',
  f=>f.routes.get(`/git/trees/${'d'.repeat(40)}`).truncated=true,
  f=>f.routes.get(`/git/trees/${'d'.repeat(40)}`).tree[0].sha='f'.repeat(40),
]) {
  appF=appFixture();change(appF);assert.notEqual((await appResolve(appF)).decisions.web,'reuse_exact');
}
for(const status of [403,404,415,429,500]) {
  appF=appFixture();appF.routes.set('/actions/artifacts/902/zip',new Error(`HTTP ${status}`));
  assert.equal((await appResolve(appF)).decisions.web,'fallback_api');
}
appF=appFixture();
assert.deepEqual((await appResolve(appF,{...appHints,web:'false'})).decisions,
  {shared:'reuse_exact',web:'not_selected',native:'reuse_exact',backend:'reuse_exact'});
assert.equal(appF.calls.includes('/actions/artifacts/902/zip'),false);

// Direct endpoint inventories, not PR changed paths or a merge-base comparison.
// Real Git objects exercise NUL/path/mode parsing; API fixtures return their
// recursive trees through the existing HTTP/receipt decoder/resolver pipeline.
const inputs=await import(pathToFileURL(`${root}/scripts/harness/ci-application-inputs.mjs`));
const inputRepo=temp+'/application-inputs';mkdirSync(inputRepo);
const gitEnv={...process.env,GIT_CONFIG_NOSYSTEM:'1',GIT_CONFIG_GLOBAL:'/dev/null',GIT_TEMPLATE_DIR:'',GIT_NO_REPLACE_OBJECTS:'1'};
const inputGit=(args,input)=>execFileSync('git',args,{cwd:inputRepo,env:gitEnv,input,stdio:['pipe','pipe','pipe']});
inputGit(['init','-q']);
const blobA=inputGit(['hash-object','-w','--stdin'],'first\n').toString().trim();
const blobB=inputGit(['hash-object','-w','--stdin'],'second\n').toString().trim();
const regular=(path,sha=blobA,mode='100644')=>({path,sha,mode,type:'blob'});
const baseFiles=[regular('backend/src/main/java/App.java'),regular('frontend/apps/web/src/app.ts'),
  regular('frontend/packages/shared/src/catalog.json'),regular('docs/architecture/current-state.md')];
function realTree(entries) {
  inputGit(['read-tree','--empty']);
  inputGit(['update-index','-z','--index-info'],Buffer.from(entries.map(e=>`${e.mode} ${e.sha}\t${e.path}\0`).join('')));
  return inputGit(['write-tree']).toString().trim();
}
function remoteTree(sha) {
  const raw=inputGit(['ls-tree','-r','-t','-z','--full-tree',sha]);
  const entries=raw.length?raw.toString('utf8').slice(0,-1).split('\0').map(record=>{
    const [metadata,path]=record.split('\t'),[mode,type,sha]=metadata.split(' ');
    return {path,mode,type,sha};
  }):[];
  return {sha,truncated:false,tree:entries};
}
const sourceTree=realTree(baseFiles);
const inv=entries=>inputs.readLocalApplicationTree(realTree(entries),inputRepo);
const sourceInventory=inputs.readLocalApplicationTree(sourceTree,inputRepo);
assert.deepEqual([...inputs.parseRemoteApplicationTree(remoteTree(sourceTree),sourceTree).leaves],
  [...sourceInventory.leaves],'Git NUL and recursive API parsing agree');
const inputChange=(path,sha=blobB,mode='100644')=>[...baseFiles.filter(e=>e.path!==path),regular(path,sha,mode)];
const commonNonInputs=['docs/architecture/current-state.md','docs/specs/features/sample-feature/spec.md',
  'docs/specs/features/sample-feature/review.md','docs/specs/features/sample-feature/work-items/first-work.md',
  'docs/executions/sample-feature/first-run.md','infra/terraform/envs/prod/main.tf',
  'infra/aws-prod/release.json','infra/prod-o11y/config.yaml','scripts/infra/aws-prod/publish.mjs'];
const frontendNonInputs=['frontend/apps/web/src/app.ts','frontend/apps/web/public/icon.png',
  'frontend/apps/web/e2e/app.test.ts','frontend/apps/native/src/app.ts','frontend/apps/native/assets/icon.png',
  'frontend/apps/native/App.tsx','frontend/apps/native/global.css'];
const backendNonInputs=['backend/src/main/java/App.java','backend/src/test/java/AppTest.java'];
const protectedPaths=['infra/postgresql/sql/V1.sql','frontend/packages/shared/src/catalog.json',
  'frontend/packages/design-system/src/theme.ts','backend/src/main/resources/application.yml',
  'backend/src/test/resources/golden.json','contracts/auth/v1/golden.json','patches/map.patch',
  '.github/workflows/harness-check.yml','scripts/harness/ci-application-inputs.mjs','scripts/other.mjs',
  'docs/executions/README.md','docs/executions/execution.template.md','docs/benchmarks/report.md',
  'docs/specs/features/Bad-Slug/spec.md','docs/specs/features/good/spec.md/child',
  'docs/specs/features/good/work-items/a/extra.md','docs/architecture/current-state.md.bak',
  'infra/terraform-extra/main.tf','frontend/apps/web/src-extra/app.ts','backend/src/main/java/App.json',
  'unknown/new.txt','README.md','frontend/apps/native/index.ts',
  'frontend/apps/web/src/deploy/code.ts','frontend/apps/web/src/Dockerfile',
  'backend/src/main/java/infra/Config.java'];
for(const name of ['package.json','package-lock.json','npm-shrinkwrap.json','pnpm-lock.yaml','yarn.lock',
  '.gitattributes','.gitignore','.gitmodules','.npmrc','.pnpmfile.cjs','.nvmrc','pnpm-workspace.yaml','turbo.json',
  'gradlew','gradlew.bat','gradle.properties','build.gradle','build.gradle.kts','settings.gradle','settings.gradle.kts',
  'tsconfig.app.json','jsconfig.json','babel.config.js','metro.config.js','next.config.mjs','vite.config.ts',
  'vitest.config.ts','jest.config.js','eslint.config.mjs','app.config.ts','.eslintrc.json']) {
  protectedPaths.push('frontend/apps/web/src/'+name,'infra/aws-prod/'+name);
}
for(const lane of appLanes) {
  for(const path of commonNonInputs) {
    const changed=inv(inputChange(path));
    assert.equal(inputs.equalApplicationInputs(lane,sourceInventory,changed),true,`${lane} ignores ${path}`);
    assert.equal(inputs.equalApplicationInputs(lane,changed,sourceInventory),true,'add/delete are symmetric');
  }
  for(const path of frontendNonInputs)assert.equal(inputs.equalApplicationInputs(lane,sourceInventory,inv(inputChange(path))),lane==='backend',`${lane}: ${path}`);
  for(const path of backendNonInputs)assert.equal(inputs.equalApplicationInputs(lane,sourceInventory,inv(inputChange(path))),lane!=='backend',`${lane}: ${path}`);
  for(const path of protectedPaths)assert.equal(inputs.equalApplicationInputs(lane,sourceInventory,inv(inputChange(path))),false,`${lane} protects ${path}`);
  const removed=inv(baseFiles.filter(e=>e.path!=='frontend/packages/shared/src/catalog.json'));
  assert.equal(inputs.equalApplicationInputs(lane,sourceInventory,removed),false,'input deletion');
  const mode=inv(inputChange('docs/architecture/current-state.md',blobA,'100755'));
  assert.equal(inputs.equalApplicationInputs(lane,sourceInventory,mode),false,'excluded mode change is not equality');
  const executableDoc=inv(inputChange('docs/specs/features/new/spec.md',blobA,'100755'));
  assert.equal(inputs.equalApplicationInputs(lane,sourceInventory,executableDoc),false,'Markdown requires 100644');
  const renamed=inv([...baseFiles.filter(e=>e.path!=='docs/architecture/current-state.md'),regular('docs/unregistered.md')]);
  assert.equal(inputs.equalApplicationInputs(lane,sourceInventory,renamed),false,'rename across exclusion boundary');
  const nonInputRename=inv([...baseFiles.filter(e=>e.path!=='docs/architecture/current-state.md'),regular('docs/specs/features/other/spec.md')]);
  assert.equal(inputs.equalApplicationInputs(lane,sourceInventory,nonInputRename),true,'rename between exclusions');
  const structure=inv([...baseFiles.filter(e=>e.path!=='docs/architecture/current-state.md'),regular('docs/architecture/current-state.md/child')]);
  assert.equal(inputs.equalApplicationInputs(lane,sourceInventory,structure),false,'file/directory conflict');
}
for(const feature of ['place-resolution-live-provider-timing-calibration',
  'place-resolution-live-calibration-bundle-preparation-recovery','paid-pilot-settled-sample-continuation']) {
  for(const path of [`docs/specs/features/${feature}/spec.md`,`docs/executions/${feature}/first-run.md`]) {
    const changed=inv(inputChange(path));
    assert.equal(inputs.equalApplicationInputs('backend',sourceInventory,changed),false,'Backend document consumer');
    assert.equal(inputs.equalApplicationInputs('web',sourceInventory,changed),true);
  }
}
const untrustedTree=realTree([...baseFiles,regular('link',blobA,'120000')]);
assert.throws(()=>inputs.readLocalApplicationTree(untrustedTree,inputRepo),inputs.ApplicationInputError);
assert.throws(()=>inputs.parseRemoteApplicationTree(remoteTree(untrustedTree),untrustedTree),inputs.ApplicationInputError);
const linkBlob=inputGit(['hash-object','-w','--stdin'],'docs/architecture/current-state.md').toString().trim();
const linkedBefore=realTree([...baseFiles,regular('link',linkBlob,'120000')]);
const linkedAfter=realTree([...inputChange('docs/architecture/current-state.md'),regular('link',linkBlob,'120000')]);
for(const tree of [linkedBefore,linkedAfter])assert.throws(()=>inputs.readLocalApplicationTree(tree,inputRepo),inputs.ApplicationInputError,
  'unchanged symlink to an excluded changed file is never partial equality');
for(const record of ['120000 blob','160000 commit','100600 blob','040000 tree'])assert.throws(()=>
  inputs.parseLocalApplicationTree(Buffer.from(`${record} ${blobA}\tfile\0`)),inputs.ApplicationInputError);
const rawEntry=path=>Buffer.from(`100644 blob ${blobA}\t${path}\0`);
for(const path of ['', '/absolute','a/','a//b','./a','a/../b','a\\b','a\nb','a\tb','a\u007fb','a\u0085b','x'.repeat(4097)]) {
  assert.throws(()=>inputs.parseLocalApplicationTree(rawEntry(path)),inputs.ApplicationInputError,path);
}
for(const raw of [Buffer.from('unterminated'),Buffer.from([0xff,0]),Buffer.concat([rawEntry('a'),rawEntry('a')]),
  Buffer.concat([rawEntry('a'),rawEntry('a/b')]),Buffer.alloc(8*1024*1024+1),
  Buffer.from(Array.from({length:20001},(_,i)=>rawEntry('f'+i).toString()).join(''))]) {
  assert.throws(()=>inputs.parseLocalApplicationTree(raw),inputs.ApplicationInputError);
}
const validRemote=remoteTree(sourceTree);
for(const mutate of [v=>{v.sha=blobA;},v=>{delete v.truncated;},v=>{v.truncated=true;},v=>{delete v.tree;},
  v=>{v.tree.push(v.tree[0]);},v=>{v.tree=v.tree.filter(e=>e.path!=='backend');},
  v=>{v.tree[0].mode='100644';},v=>{v.tree[0].sha='A'.repeat(40);},v=>{v.tree[0].path='../invalid';},
  v=>{v.tree[0].path='bad\ud800';},v=>{v.tree[0].type='unknown';},v=>{v.extra='x'.repeat(8*1024*1024);},
  v=>{v.tree=Array.from({length:20001},(_,i)=>regular('f'+i));}]) {
  const value=structuredClone(validRemote);mutate(value);
  assert.throws(()=>inputs.parseRemoteApplicationTree(value,sourceTree),inputs.ApplicationInputError);
}
assert.equal(inputs.parseLocalApplicationTree(rawEntry('x'.repeat(4096))).leaves.size,1);
assert.equal(inputs.parseLocalApplicationTree(Buffer.from(Array.from({length:20000},(_,i)=>rawEntry('f'+i).toString()).join(''))).leaves.size,20000);
assert.throws(()=>inputs.readLocalApplicationTree('--help',inputRepo),inputs.ApplicationInputError);
assert.throws(()=>inputs.readLocalApplicationTree('0'.repeat(40),inputRepo),inputs.ApplicationInputError);
assert.throws(()=>inputs.equalApplicationInputs('infra',sourceInventory,sourceInventory),inputs.ApplicationInputError);
const unicode=inv([regular('z'),regular('é'),regular('e\u0301')]);
assert.deepEqual([...unicode.leaves.keys()],['e\u0301','z','é'],'byte order, no Unicode normalization');
const changedDocs=realTree(inputChange('docs/architecture/current-state.md'));
function partialFixture(entries=inputChange('docs/architecture/current-state.md'), mutate=()=>{}) {
  const actualTree=realTree(entries);
  const f=appFixture(state=>{
    state.tested.tree.sha=sourceTree;
    for(const lane of appLanes)state.receipts[lane].testedTree=sourceTree;
    mutate(state);
  });
  f.options={...f.options,cwd:inputRepo,actual:{...appActual,tree:actualTree}};
  f.routes.set(`/git/trees/${sourceTree}?recursive=1`,remoteTree(sourceTree));
  return f;
}
appF=partialFixture();
let partial=await appResolve(appF);
assert.deepEqual(partial.decisions,Object.fromEntries(appLanes.map(lane=>[lane,'reuse_exact'])));
assert.equal(appF.calls.filter(path=>path===`/git/trees/${sourceTree}?recursive=1`).length,1);
for(const lane of appLanes) {
  assert.equal(partial.observations[lane].sourceMatch,'lane-inputs');
  assert.equal(partial.observations[lane].testedTree,sourceTree);
  assert.equal(partial.observations[lane].actualTree,changedDocs);
  assert.equal(partial.observations[lane].controlVersion,'pinpop-ci-application-control-v2');
}
appF=partialFixture(inputChange('frontend/apps/web/src/app.ts'));
assert.deepEqual((await appResolve(appF)).decisions,{shared:'fallback_tree',web:'fallback_tree',native:'fallback_tree',backend:'reuse_exact'});
appF=partialFixture(inputChange('backend/src/main/java/App.java'));
assert.deepEqual((await appResolve(appF)).decisions,{shared:'reuse_exact',web:'reuse_exact',native:'reuse_exact',backend:'fallback_tree'});
for(const mutate of [state=>{state.receipts.web.testedTree=changedDocs;},state=>{state.tested.parents=[];},
  state=>{state.receipts.web.controlDigest='f'.repeat(64);},state=>{state.receipts.web.lanePlanDigest='f'.repeat(64);},
  state=>{state.receipts.web.controlVersion='pinpop-ci-application-control-v1';},
  state=>{state.run.conclusion='cancelled';},state=>{state.run.updated_at='2026-10-09T00:00:01Z';},
  state=>{state.run.run_attempt=2;}]) {
  assert.notEqual((await appResolve(partialFixture(undefined,mutate))).decisions.web,'reuse_exact');
}
for(const bad of [{...remoteTree(sourceTree),truncated:true},new Error('HTTP 500'),new Error('timeout')]) {
  appF=partialFixture();appF.routes.set(`/git/trees/${sourceTree}?recursive=1`,bad);
  assert.equal((await appResolve(appF)).decisions.web,bad instanceof Error?'fallback_api':'fallback_tree');
}
appF=partialFixture([...baseFiles,regular('link',blobA,'120000')]);
assert.equal((await appResolve(appF)).decisions.web,'fallback_tree','nonregular local inventory cannot reach exact');
appF=partialFixture();appF.options.actual={...appF.options.actual,tree:'0'.repeat(40)};
assert.equal((await appResolve(appF)).decisions.web,'fallback_tree','missing local object');
appF=partialFixture();
assert.equal((await appResolve(appF,{...appHints,web:'false'})).decisions.web,'not_selected');
// Invocation cache may share a read, but must not survive into the next run.
appF=partialFixture();await appResolve(appF);
appF.routes.set(`/git/trees/${sourceTree}?recursive=1`,{...remoteTree(sourceTree),truncated:true});
assert.equal((await appResolve(appF)).decisions.web,'fallback_tree');
console.log('application input direct-tree exclusion, bounded inventory and resolver matrix passed');
console.log('v1 compatibility and split application receipt/HTTP/resolver safety matrix passed');
JS
}

expect_pass "post-merge receipt, closed resolver and shadow workflow contract" \
  run_post_merge_validation_contract
