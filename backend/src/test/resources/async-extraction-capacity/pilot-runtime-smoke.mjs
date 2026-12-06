import assert from 'node:assert/strict';
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { createHash, randomUUID } from 'node:crypto';
import { spawn } from 'node:child_process';
import { apiRequest, withAccessToken } from './pilot-auth.mjs';
import { clientRequestId } from './pilot-identity.mjs';
import { readQuota } from './pilot-observations.mjs';
import { applicationIdentity, verifyTargets } from './pilot-targets.mjs';

// This fixture never replies GRANT. Even after a real Worker claim, provider sends stay zero.
const settings = JSON.parse(readFileSync(process.argv[2]));
const plan = JSON.parse(readFileSync(settings.plan));
const sha = bytes => createHash('sha256').update(bytes).digest('hex');
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
const children = [], deadline = performance.now() + 80000;
let failure = null;
try {
  const psql = { path: settings.psql, sha256: sha(readFileSync(settings.psql)) };
  settings.targets.db.identity = applicationIdentity(settings.targets, settings.sessions, psql);
  const publicTargets = { application: settings.targets.db.identity, rabbit: settings.targets.rabbit.identity,
    control: 'synthetic-control-verified-separately', controlBinding: { systemIdentifier: '2234567890123456789' } };
  await verifyTargets({ credentials: { targets: settings.targets, sessions: settings.sessions, targetProbe: { psql } }, targets: publicTargets });
  console.log('actual runtime-role PostgreSQL identity and Rabbit management/AMQP identity agree; disposable psql bridge');
  if (!settings.targetsOnly) {
  for (const role of ['api', 'worker']) {
    const nonce = randomUUID(), messages = [], candidate = 'a'.repeat(40), planDigest = sha(JSON.stringify(plan));
    const cp = readdirSync(settings.bundle).filter(name => name.endsWith('.jar')).sort().map(name => join(settings.bundle, name)).join(':');
    const child = spawn(settings.java, ['-Xms128m', '-Xmx512m', '-Duser.timezone=UTC', '-Djdk.httpclient.disableRetryConnect=true',
      '-Djdk.httpclient.redirects.retrylimit=1', '--add-opens=java.base/java.io=ALL-UNNAMED', '-cp', cp,
      'com.pinpop.extractionjob.benchmark.PaidPilotRuntime', role], { stdio: ['ignore', 'ignore', 'pipe', 'pipe', 'pipe'],
      detached: true, env: { LANG: 'C.UTF-8', PATH: '/usr/bin:/bin' } });
    let outgoing = 0, incoming = 0, buffered = Buffer.alloc(0);
    const send = (type, fields = {}) => {
      const bytes = Buffer.from(JSON.stringify({ type, nonce, generation: 1, sequence: ++outgoing, ...fields }));
      const header = Buffer.alloc(4); header.writeUInt32BE(bytes.length); child.stdio[3].write(Buffer.concat([header, bytes]));
    };
    child.stdio[3].on('error', () => {});
    child.stderr.on('data', bytes => process.stderr.write(`${role}: ${bytes.toString()}`));
    child.stdio[4].on('data', chunk => {
      try {
        buffered = Buffer.concat([buffered, chunk]);
        while (buffered.length >= 4) {
          const size = buffered.readUInt32BE(); assert.ok(size > 0 && size <= 16384);
          if (buffered.length < 4 + size) break;
          const message = JSON.parse(buffered.subarray(4, 4 + size)); buffered = buffered.subarray(4 + size);
          assert.equal(message.nonce, nonce); assert.equal(message.sequence, ++incoming); messages.push(message);
        }
      } catch { failure = new Error('invalid fixture child IPC'); }
    });
    const state = { child, send, messages, role, code: undefined }; children.push(state);
    child.on('error', () => { failure = new Error('fixture JVM unavailable'); });
    child.on('exit', code => { state.code = code; });
    send('BIND', { candidate, planDigest, role, manifest: { path: settings.manifestPath, count: 35, sha256: sha(readFileSync(settings.manifestPath)) },
      targets: settings.targets, sessions: role === 'api' ? settings.sessions : [], providers: role === 'api' ? {} : Object.fromEntries(
        ['apify','gemini','kakao'].map(name => [name, JSON.stringify({ credential: 'synthetic-fixture', accountEvidence: {
          httpAdditionalChargeZeroVerified: true, actorHardCapVerified: true, actorNoOverageVerified: true } })])) });
  }
  const api = children.find(c => c.role === 'api');
  while (!api.messages.some(m => m.type === 'HELLO')) {
    assert.equal(failure, null); assert.ok(performance.now() < deadline, 'fixture startup deadline');
    assert.equal(api.code, undefined, 'API exited before HELLO'); await pause(20);
  }
  console.log('API HELLO and 12 real Native confirmations complete');
  const origin = `http://127.0.0.1:${settings.targets.apiPort}`;
  const row = plan.jobs[0]; const input = JSON.parse(readFileSync(settings.manifestPath))[row.index];
  settings.sessions.forEach(path => assert.equal(JSON.parse(readFileSync(path)).version, 1));
  const ownerState = JSON.parse(readFileSync(settings.sessions[row.ownerSlot]));
  // Ask the helper to refresh now; the server still validates the real Native token.
  writeFileSync(settings.sessions[row.ownerSlot], JSON.stringify({ ...ownerState, accessExpiresAt: new Date(Date.now() - 1).toISOString() }));
  await withAccessToken(settings.sessions[row.ownerSlot], origin, undefined, async token => {
    const me = await apiRequest(origin, '/api/v1/auth/me', { token }); assert.equal(me.status, 200);
  });
  console.log('real Native refresh and authenticated me complete');
  const quota = await readQuota({ targets: settings.targets, deadlineNs: process.hrtime.bigint() + 4_000_000_000n });
  assert.deepEqual(quota, { utcHour: Math.floor(Date.now() / 3600000), apify: 100, gemini: 100, kakao: 1000 });
  const sample = JSON.parse(readFileSync(join(settings.targets.proofDirectory, 'observation-api.json')));
  assert.equal(sample.pid, api.child.pid); assert.ok(sample.metrics.cpuMillis > 0);
  assert.ok(sample.metrics.heapUsedBytes > 0); assert.ok(sample.metrics.dbPoolWaitMillis > 0);
  console.log('actual API pool quota query and process/Hikari observation complete');
  while (!children.every(c => c.messages.some(m => m.type === 'HELLO'))) {
    assert.equal(failure, null); assert.ok(performance.now() < deadline, 'fixture Worker startup deadline');
    assert.ok(children.every(c => c.code === undefined), 'Worker exited before HELLO'); await pause(20);
  }
  const reply = await withAccessToken(settings.sessions[row.ownerSlot], origin, undefined, token => apiRequest(origin,
    `/api/${row.resultProfile === 'QUALITY_V2' ? 'v2' : 'v1'}/extraction-jobs`, { method: 'POST', token,
      body: { url: input.url, clientRequestId: clientRequestId(settings.targets.campaign, 0), deviceRegistrationId: null } }));
  assert.equal(reply.status, 202);
  assert.notEqual(JSON.parse(readFileSync(settings.sessions[row.ownerSlot])).refreshToken, ownerState.refreshToken);
  const worker = children.find(c => c.role === 'worker');
  while (!worker.messages.some(m => m.type === 'HTTP_REQUEST')) {
    assert.equal(failure, null); assert.ok(performance.now() < deadline, 'fixture Worker claim deadline'); await pause(20);
  }
  assert.ok(worker.messages.some(m => m.type === 'JOB_STARTED' && m.jobSeq === 0 && m.fenced === true && m.correlation === reply.body.jobId));
  assert.equal(worker.messages.filter(m => m.type === 'HTTP_REQUEST').length, 1);
  children.forEach(c => c.send('STOP'));
  const stopDeadline = performance.now() + 12000;
  while (children.some(c => c.code === undefined) && performance.now() < stopDeadline) await pause(20);
  assert.ok(children.every(c => c.code === 0), 'both Spring runtimes must close normally');
  assert.ok(!worker.messages.some(m => m.type === 'HTTP_SETTLE' && m.sent === true));
  console.log('two HELLOs; 12 Native confirmations; real refresh; HTTP202; fenced claim; no HTTP grant/send; both exit0');
  }
} finally {
  for (const { child, code } of children) if (code === undefined) { try { process.kill(-child.pid, 'SIGKILL'); } catch {} }
}
