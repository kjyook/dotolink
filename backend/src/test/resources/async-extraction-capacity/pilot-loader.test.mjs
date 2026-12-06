import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { mkdtempSync, realpathSync, writeFileSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { randomUUID } from 'node:crypto';
import { offerJob, readResult } from './pilot-loader.mjs';
import { proofDigest } from './pilot-proof.mjs';

const plan = JSON.parse(readFileSync(new URL('./live-plan.json', import.meta.url)));
async function fixture(profile, handler) {
  const directory = realpathSync(mkdtempSync(join(tmpdir(), 'pinpop-w1-loader-')));
  const owners = Array.from({ length: 12 }, () => randomUUID());
  const jobSeq = plan.jobs.findIndex(row => row.resultProfile === profile), row = plan.jobs[jobSeq];
  const state = { version: 1, ownerId: owners[row.ownerSlot], sessionId: randomUUID(), accessToken: 'synthetic-access',
    accessExpiresAt: new Date(Date.now() + 600000).toISOString(), refreshToken: 'synthetic-refresh',
    refreshIdleExpiresAt: new Date(Date.now() + 86400000).toISOString(),
    sessionAbsoluteExpiresAt: new Date(Date.now() + 86400000).toISOString(), refreshInFlight: false };
  const session = join(directory, 'session.json'); writeFileSync(session, JSON.stringify(state), { mode: 0o600 });
  const server = createServer((request, response) => {
    assert.equal(request.headers.authorization, 'Bearer synthetic-access'); assert.equal(request.headers.cookie, undefined);
    handler(request, response);
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  return { directory, row, jobSeq, session, state, targets: { campaign: randomUUID(), apiPort: server.address().port, owners, proofDirectory: directory },
    close: async () => { server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); rmSync(directory, { recursive: true, force: true }); } };
}
function send(response, status, body) { response.writeHead(status, { 'Content-Type': 'application/json' }); response.end(JSON.stringify(body)); }
const problem = (code, status = 409) => ({ type: 'https://pinpop.example/problems/extraction-job',
  title: 'Extraction job request failed', status, code, retryable: status === 503 });

test('scheduler denies a prepared request without a POST; a granted request has one actual send', async () => {
  let posts = 0; const job = randomUUID();
  const f = await fixture('QUALITY_V2', async (request, response) => {
    assert.equal(request.method, 'POST'); assert.equal(request.url, '/api/v2/extraction-jobs');
    let data = ''; for await (const chunk of request) data += chunk;
    const body = JSON.parse(data); assert.match(body.clientRequestId, /^[0-9a-f-]{36}$/);
    assert.equal(body.deviceRegistrationId, null); posts++;
    send(response, 202, { schemaVersion: 'extraction-job.v1', jobId: job });
  });
  try {
    const request = { ...f, input: { url: 'https://www.instagram.com/p/Fixture01/', rightsExpiresAt: new Date(Date.now() + 60000).toISOString() } };
    assert.deepEqual(await offerJob({ ...request, beforeSend: async () => false }), { status: 0, correlation: null, typedRejection: false });
    assert.equal(posts, 0);
    assert.deepEqual(await offerJob({ ...request, beforeSend: async () => true }), { status: 202, correlation: job, typedRejection: false });
    assert.equal(posts, 1);
  } finally { await f.close(); }
});

test('both profiles preserve NO_CANDIDATE and distinguish HTTP failure from proof failure without retry', async () => {
  for (const profile of ['LEGACY_V1', 'QUALITY_V2']) for (const outcome of ['empty', 'invalid-proof', 'projection-invalid', 'server-failed']) {
    const job = randomUUID(), empty = outcome === 'empty'; let reads = 0;
    const proof = outcome === 'invalid-proof' ? 'synthetic-invalid-proof' : null;
    const candidate = outcome === 'invalid-proof' ? profile === 'QUALITY_V2' ? 'pc-1:kakao:1001' : 'synthetic-candidate' : null;
    const f = await fixture(profile, (request, response) => {
      reads++;
      if (!request.url.endsWith('/result')) return send(response, 200, { schemaVersion: 'extraction-job.v1', jobId: job,
        status: empty ? 'NO_CANDIDATE' : 'READY', candidateCount: empty ? 0 : 1,
        completedAt: new Date(Date.now() - 1000).toISOString(), expiresAt: new Date(Date.now() + 60000).toISOString() });
      if (outcome === 'server-failed') return send(response, 503, problem('INTERNAL_RETRYABLE', 503));
      if (outcome === 'projection-invalid') return send(response, 409, problem('RESULT_PROJECTION_INVALID'));
      if (empty && profile === 'LEGACY_V1') return send(response, 409, problem('RESULT_EMPTY'));
      const candidates = candidate ? [{ candidateId: profile === 'QUALITY_V2' ? 'kc-1' : candidate,
        provider: 'KAKAO', providerPlaceId: '1001' }] : [];
      const result = { schemaVersion: `extraction-job-selection.${profile === 'QUALITY_V2' ? 'v2' : 'v1'}`,
        jobId: job, saveProof: proof, places: [{ ...(profile === 'QUALITY_V2' ? { placeContextId: 'pc-1', lookup: { candidates } } : { candidates }) }] };
      send(response, 200, profile === 'QUALITY_V2' ? { schemaVersion: 'extraction-job-selection.v2', profile, result } : result);
    });
    try {
      const observed = { campaign: f.targets.campaign, jobSeq: f.jobSeq, profile, owner: f.state.ownerId,
        job, eligible: !empty, proof, candidate };
      writeFileSync(join(f.directory, `proof-${f.jobSeq}.json`), JSON.stringify({ version: 1, campaign: f.targets.campaign,
        jobSeq: f.jobSeq, profile, eligible: !empty, proof: empty ? 'not-eligible' : 'proof-failed', digest: proofDigest(observed) }), { mode: 0o600 });
      const call = readResult({ ...f, correlation: job });
      if (outcome === 'server-failed') assert.deepEqual(await call, { failure: 'RESULT_READ_FAILED' });
      else assert.deepEqual(await call, { proof: empty ? 'not-eligible' : 'proof-failed', eligible: !empty });
      assert.equal(reads, 2);
      const evidence = JSON.parse(readFileSync(join(f.directory, `http-result-${f.jobSeq}.json`)));
      assert.equal(evidence.code, outcome === 'server-failed' ? 'INTERNAL_RETRYABLE'
        : outcome === 'projection-invalid' ? 'RESULT_PROJECTION_INVALID' : empty && profile === 'LEGACY_V1' ? 'RESULT_EMPTY' : 'NONE');
      assert.ok(!JSON.stringify(evidence).includes(job)); assert.ok(!JSON.stringify(evidence).includes('synthetic-invalid-proof'));
    } finally { await f.close(); }
  }
});

test('a stalled authenticated result GET remains an observed read failure', async () => {
  let reads = 0;
  const f = await fixture('QUALITY_V2', (_request, response) => {
    reads++;
    response.writeHead(200, { 'Content-Type': 'application/json' });
    response.write('{"schemaVersion":');
  });
  try {
    assert.deepEqual(await readResult({ ...f, correlation: randomUUID() }), { failure: 'RESULT_READ_FAILED' });
    assert.equal(reads, 1);
    const evidence = JSON.parse(readFileSync(join(f.directory, `http-job-${f.jobSeq}.json`)));
    assert.equal(evidence.status, null);
  } finally { await f.close(); }
});

test('malformed or foreign 5xx results hard stop at both authenticated GET endpoints', async () => {
  const malformed = [
    () => ({}),
    () => ({ ...problem('INTERNAL_RETRYABLE', 503), jobId: randomUUID() }),
    () => ({ ...problem('INTERNAL_RETRYABLE', 503), status: 401, code: 'UNAUTHORIZED' }),
  ];
  for (const stage of ['job', 'result']) for (const makeBody of malformed) {
    const job = randomUUID(); let reads = 0;
    const f = await fixture('QUALITY_V2', (request, response) => {
      reads++;
      if (stage === 'job' || request.url.endsWith('/result')) return send(response, 503, makeBody());
      send(response, 200, { schemaVersion: 'extraction-job.v1', jobId: job, status: 'READY',
        candidateCount: 1, completedAt: new Date(Date.now() - 1000).toISOString(),
        expiresAt: new Date(Date.now() + 60000).toISOString() });
    });
    try {
      await assert.rejects(readResult({ ...f, correlation: job }), /pilot HTTP loader binding unconfirmed/);
      assert.equal(reads, stage === 'job' ? 1 : 2);
      const evidence = JSON.parse(readFileSync(join(f.directory, `http-${stage}-${f.jobSeq}.json`)));
      assert.equal(evidence.status, 503);
      assert.equal(evidence.code, 'UNRECOGNIZED');
    } finally { await f.close(); }
  }
});
