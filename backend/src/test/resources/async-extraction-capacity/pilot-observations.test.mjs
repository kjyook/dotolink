import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, realpathSync, writeFileSync, readFileSync, rmSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { randomUUID } from 'node:crypto';
import { readQuota, observeResources } from './pilot-observations.mjs';

const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
const directory = () => realpathSync(mkdtempSync(join(tmpdir(), 'pinpop-w1-observation-')));
test('quota uses a nonce-bound current response and refuses stale UTC-hour or reused marker', async () => {
  const dir = directory(), targets = { campaign: randomUUID(), proofDirectory: dir };
  try {
    for (const stale of [false, true]) {
      const pending = readQuota({ targets });
      const request = JSON.parse(readFileSync(join(dir, 'quota-request.json')));
      const quota = { utcHour: Math.floor(Date.now() / 3600000) - Number(stale), apify: 81, gemini: 79, kakao: 730 };
      writeFileSync(join(dir, `quota-response-${request.nonce}.json`), JSON.stringify({ version: 1, campaign: targets.campaign,
        nonce: request.nonce, quota, observedAt: Date.now() }), { mode: 0o600 });
      if (stale) await assert.rejects(pending); else assert.deepEqual(await pending, quota);
      assert.equal(existsSync(join(dir, 'quota-request.json')), false);
    }
    writeFileSync(join(dir, 'quota-request.json'), 'in-flight', { mode: 0o600 });
    await assert.rejects(readQuota({ targets, deadlineNs: process.hrtime.bigint() + 2_000_000_000n }));
    assert.equal(readFileSync(join(dir, 'quota-request.json'), 'utf8'), 'in-flight');
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test('process RSS comes from the bound real process and absent Rabbit samples never become zero', async () => {
  const dir = directory(), campaign = randomUUID(); let missing = false, calls = 0, delay = 0;
  const server = createServer((request, response) => {
    assert.equal(request.method, 'GET'); assert.ok(request.url.startsWith('/api/queues/%2F/pinpop.extraction.jobs.v1.ready?'));
    calls++; setTimeout(() => response.end(JSON.stringify({ name: 'pinpop.extraction.jobs.v1.ready', vhost: '/',
      messages_ready: 3, ...(missing ? {} : { messages_unacknowledged: 1 }) })), delay);
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  try {
    const birth = execFileSync('/bin/ps', ['-p', String(process.pid), '-o', 'lstart='], { encoding: 'utf8', env: { LC_ALL: 'C', TZ: 'UTC' } }).trim();
    for (const role of ['api', 'worker']) writeFileSync(join(dir, `observation-${role}.json`), JSON.stringify({ version: 1, campaign, role,
      pid: process.pid, startedAt: Date.parse(`${birth} UTC`), observedAt: Date.now(),
      metrics: { cpuMillis: 12, heapUsedBytes: 12345, gcPauseMillis: 0, dbPoolWaitMillis: 0.12 } }), { mode: 0o600 });
    const targets = { campaign, proofDirectory: dir, rabbit: { managementPort: server.address().port, vhost: '/', username: 'fixture', password: 'fixture' } };
    const argumentsForCall = () => ({ targets });
    const result = await observeResources(argumentsForCall());
    assert.ok(result.api.rssBytes > 0); assert.ok(result.worker.rssBytes > 0); assert.deepEqual(result.rabbit, { ready: 3, unacked: 1 });
    missing = true; await assert.rejects(observeResources(argumentsForCall())); assert.equal(calls, 2);
    missing = false; delay = 650;
    for (const role of ['api', 'worker']) {
      const path = join(dir, `observation-${role}.json`), sample = JSON.parse(readFileSync(path));
      writeFileSync(path, JSON.stringify({ ...sample, observedAt: Date.now() - 3500 }));
    }
    await assert.rejects(observeResources(argumentsForCall()));
  } finally { server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); rmSync(dir, { recursive: true, force: true }); }
});

test('an already written quota response cannot escape a cancelled or elapsed callback', async () => {
  for (const abort of [true, false]) {
    const dir = directory(), targets = { campaign: randomUUID(), proofDirectory: dir }, controller = new AbortController();
    try {
      const pending = readQuota({ targets, signal: controller.signal, deadlineNs: process.hrtime.bigint() + 50_000_000n });
      const request = JSON.parse(readFileSync(join(dir, 'quota-request.json')));
      writeFileSync(join(dir, `quota-response-${request.nonce}.json`), JSON.stringify({ version: 1, campaign: targets.campaign,
        nonce: request.nonce, quota: { utcHour: Math.floor(Date.now() / 3600000), apify: 100, gemini: 100, kakao: 1000 },
        observedAt: Date.now() }), { mode: 0o600 });
      if (abort) controller.abort();
      else { const until = performance.now() + 70; while (performance.now() < until) { /* Delayed event-loop callback. */ } }
      await assert.rejects(pending);
    } finally { rmSync(dir, { recursive: true, force: true }); }
  }
});
