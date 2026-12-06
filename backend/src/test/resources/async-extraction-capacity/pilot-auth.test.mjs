import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { mkdtempSync, realpathSync, writeFileSync, readFileSync, rmSync, chmodSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { randomUUID } from 'node:crypto';
import { withAccessToken, apiOrigin } from './pilot-auth.mjs';

async function fixture(handler) {
  const dir = realpathSync(mkdtempSync(join(tmpdir(), 'pinpop-w1-auth-'))), path = join(dir, 'slot.json');
  const now = Date.now(), state = { version: 1, ownerId: randomUUID(), sessionId: randomUUID(),
    accessToken: 'synthetic-access', accessExpiresAt: new Date(now + 1000).toISOString(), refreshToken: 'synthetic-refresh',
    refreshIdleExpiresAt: new Date(now + 7 * 86400000).toISOString(), sessionAbsoluteExpiresAt: new Date(now + 30 * 86400000).toISOString(),
    refreshInFlight: false };
  writeFileSync(path, JSON.stringify(state), { mode: 0o600 });
  const server = createServer(handler);
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  return { dir, path, state, origin: `http://127.0.0.1:${server.address().port}`,
    close: async () => { server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); rmSync(dir, { recursive: true, force: true }); } };
}

test('twelve captured session paths can keep their identity while concurrent callbacks rotate opaque tokens once', async () => {
  let refreshes = 0, fixtureState;
  const f = await fixture(async (request, response) => {
    assert.equal(request.url, '/api/v1/auth/session/refresh'); assert.equal(request.method, 'POST');
    assert.equal(request.headers.authorization, undefined); assert.equal(request.headers.cookie, undefined);
    let body = ''; for await (const chunk of request) body += chunk;
    assert.equal(JSON.parse(body).refreshToken, 'synthetic-refresh');
    const id = JSON.parse(body).requestId;
    assert.match(id, /^pp_rq_v1\.[A-Za-z0-9_-]{22}$/);
    assert.equal(Buffer.from(id.slice(9), 'base64url').toString('base64url'), id.slice(9));
    refreshes++;
    await new Promise(resolve => setTimeout(resolve, 20));
    response.setHeader('Content-Type', 'application/json'); response.end(JSON.stringify({ kind: 'session-issued',
      accessToken: 'synthetic-next-access', accessExpiresAt: new Date(Date.now() + 900000).toISOString(),
      refreshToken: 'synthetic-next-refresh', refreshIdleExpiresAt: fixtureState.refreshIdleExpiresAt,
      sessionAbsoluteExpiresAt: fixtureState.sessionAbsoluteExpiresAt }));
  });
  fixtureState = f.state;
  try {
    const bindings = [f.path];
    for (let slot = 1; slot < 12; slot++) {
      const path = join(f.dir, `slot-${slot}.json`); bindings.push(path);
      writeFileSync(path, JSON.stringify({ ...f.state, ownerId: randomUUID(), sessionId: randomUUID(),
        accessExpiresAt: new Date(Date.now() + 600000).toISOString() }), { mode: 0o600 });
    }
    const tokens = await Promise.all([0, 0, 0].map(slot => withAccessToken(bindings[slot], f.origin, undefined, async token => token)));
    assert.deepEqual(tokens, Array(3).fill('synthetic-next-access')); assert.equal(refreshes, 1);
    for (const path of bindings.slice(1)) assert.equal(await withAccessToken(path, f.origin, undefined, async token => token), 'synthetic-access');
    assert.equal(refreshes, 1);
    const stored = JSON.parse(readFileSync(f.path));
    assert.equal(stored.ownerId, f.state.ownerId); assert.equal(stored.sessionId, f.state.sessionId);
    assert.equal(stored.refreshInFlight, false); assert.equal(statSync(f.path).mode & 0o777, 0o600);
  } finally { await f.close(); }
});

test('ambiguous refresh leaves a durable marker and never guesses a retry', async () => {
  let calls = 0; const f = await fixture((request) => { calls++; request.destroy(); });
  try {
    await assert.rejects(withAccessToken(f.path, f.origin, undefined, async () => assert.fail('must not send workload')));
    assert.equal(JSON.parse(readFileSync(f.path)).refreshInFlight, true);
    await assert.rejects(withAccessToken(f.path, f.origin, undefined, async () => assert.fail('must not retry')));
    assert.equal(calls, 1);
  } finally { await f.close(); }
});

test('a slow proof callback cannot block a subsequent offer using the same owner token', async () => {
  let calls = 0; const f = await fixture((_request, response) => { calls++; response.end('{}'); });
  const entered = Promise.withResolvers(), release = Promise.withResolvers();
  try {
    writeFileSync(f.path, JSON.stringify({ ...f.state, accessExpiresAt: new Date(Date.now() + 600000).toISOString() }));
    const proof = withAccessToken(f.path, f.origin, undefined, async token => {
      entered.resolve(); await release.promise; return token;
    });
    await entered.promise;
    const offered = await withAccessToken(f.path, f.origin, AbortSignal.timeout(500), async token => token);
    assert.equal(offered, 'synthetic-access');
    release.resolve(); assert.equal(await proof, offered); assert.equal(calls, 0);
  } finally { release.resolve(); await f.close(); }
});

test('insecure file, non-loopback API and cancelled callback are refused before refresh', async () => {
  let calls = 0; const f = await fixture((_request, response) => { calls++; response.end('{}'); });
  try {
    assert.throws(() => apiOrigin('https://api.example.invalid/'));
    assert.throws(() => apiOrigin(`${f.origin}/nested`));
    chmodSync(f.path, 0o644);
    await assert.rejects(withAccessToken(f.path, f.origin, undefined, async () => {}));
    chmodSync(f.path, 0o600);
    await assert.rejects(withAccessToken(f.path, f.origin, AbortSignal.abort(), async () => {}));
    assert.equal(calls, 0);
  } finally { await f.close(); }
});
