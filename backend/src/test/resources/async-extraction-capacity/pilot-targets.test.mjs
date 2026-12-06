import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomUUID } from 'node:crypto';
import { mkdtempSync, realpathSync, writeFileSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createServer as httpServer } from 'node:http';
import { createServer as tcpServer } from 'node:net';
import { applicationIdentity, verifyTargetArtifacts, verifyTargets } from './pilot-targets.mjs';

const sha = value => createHash('sha256').update(value).digest('hex');
function startFrame(cluster, truncated = false) {
  const short = value => Buffer.concat([Buffer.from([Buffer.byteLength(value)]), Buffer.from(value)]);
  const long = value => { const length = Buffer.alloc(4); length.writeUInt32BE(value.length); return Buffer.concat([length, value]); };
  const capabilities = Buffer.concat([short('connection.blocked'), Buffer.from('t'), Buffer.from([1])]);
  const properties = Buffer.concat([short('cluster_name'), Buffer.from('S'), long(Buffer.from(cluster)),
    short('capabilities'), Buffer.from('F'), long(capabilities)]);
  const payload = Buffer.concat([Buffer.from([0,10,0,10,0,9]), long(properties),
    ...(truncated ? [] : [long(Buffer.from('PLAIN')), long(Buffer.from('en_US'))])]);
  const header = Buffer.alloc(7); header[0] = 1; header.writeUInt32BE(payload.length, 3);
  return Buffer.concat([header, payload, Buffer.from([0xce])]);
}
async function fixture(t) {
  const dir = realpathSync(mkdtempSync(join(tmpdir(), 'pinpop-target-test-')));
  const cluster = `pinpop-w1-rabbit-${randomUUID()}`, state = { cluster, http: 0, amqp: 0, headerBytes: 0 };
  const management = httpServer((req, res) => {
    state.http++; assert.equal(req.method, 'GET'); assert.equal(req.url, '/api/overview');
    assert.equal(req.headers.authorization, `Basic ${Buffer.from('fixture:synthetic-rabbit').toString('base64')}`);
    res.end(JSON.stringify({ cluster_name: cluster }));
  });
  const sockets = new Set();
  const amqp = tcpServer(socket => {
    sockets.add(socket); socket.on('close', () => sockets.delete(socket)); socket.on('error', () => {});
    socket.on('data', bytes => {
      state.amqp++; state.headerBytes += bytes.length; assert.deepEqual(bytes, Buffer.from([65,77,81,80,0,0,9,1]));
      const frame = state.malformed ? Buffer.alloc(7, 255) : startFrame(state.cluster, state.truncated);
      socket.write(frame.subarray(0, 5)); socket.write(frame.subarray(5));
    });
  });
  await Promise.all([new Promise(resolve => management.listen(0, '127.0.0.1', resolve)), new Promise(resolve => amqp.listen(0, '127.0.0.1', resolve))]);
  t.after(async () => { sockets.forEach(socket => socket.destroy()); await Promise.all([
    new Promise(resolve => management.close(resolve)), new Promise(resolve => amqp.close(resolve))]); rmSync(dir, { recursive: true, force: true }); });
  const result = { systemIdentifier: '1234567890123456789', databaseOid: 16384, database: 'pinpop',
    role: 'pinpop_auth_runtime', inRecovery: false, readOnly: 'on' };
  const executable = join(dir, 'psql');
  const rewrite = value => writeFileSync(executable, `#!/bin/sh\n[ "$PGHOST" = 127.0.0.1 ] && [ "$PGUSER" = pinpop_auth_runtime ] && [ "$PGCONNECT_TIMEOUT" = 2 ] && [ "$PGSSLMODE" = disable ] && [ "$1" = -X ] && [ "$2" = --no-password ] || exit 9\ncase "$PGOPTIONS" in *default_transaction_read_only=on*statement_timeout=1000*) ;; *) exit 10;; esac\nprintf '%s\\n' '${JSON.stringify(value)}'\n`, { mode: 0o700 });
  rewrite(result);
  const psql = { path: executable, sha256: sha(readFileSync(executable)) };
  const sessions = Array.from({ length: 12 }, (_, n) => { const path = join(dir, `session-${n}.json`); writeFileSync(path, '{}', { mode: 0o600 }); return path; });
  const used = new Set([management.address().port, amqp.address().port]);
  const spare = () => { let value = 54000; while (used.has(value)) value++; used.add(value); return value; };
  const runtime = { version: 1, campaign: randomUUID(), owners: sessions.map(() => randomUUID()), proofDirectory: dir,
    apiPort: spare(), workerPort: spare(),
    db: { port: spare(), database: 'pinpop', role: 'pinpop_auth_runtime', password: 'synthetic-db', identity: '',
      systemIdentifier: result.systemIdentifier, databaseOid: result.databaseOid },
    rabbit: { port: amqp.address().port, managementPort: management.address().port, vhost: '/',
      username: 'fixture', password: 'synthetic-rabbit', identity: cluster }, secrets: { fixture: 'synthetic-secret' },
    providerSettings: { actorBuild: '1.2.3', actorMaxUsd: '0.01', model: 'gemini-3.5-flash-lite' } };
  runtime.db.identity = applicationIdentity(runtime, sessions, psql);
  const targets = { application: runtime.db.identity, rabbit: cluster, control: 'synthetic-control', controlBinding: { systemIdentifier: '2234567890123456789' } };
  const credentials = { targets: runtime, sessions, targetProbe: { psql }, providers: {} };
  return { credentials, targets, state, result, rewrite, psql };
}

test('target preflight binds the approved executable and reads PG plus both Rabbit ports without authenticating AMQP', async t => {
  const f = await fixture(t);
  verifyTargetArtifacts({ targets: f.targets, runtime: { artifacts: [f.psql] } });
  assert.strictEqual(await verifyTargets(f), f.targets);
  assert.equal(f.state.http, 1); assert.equal(f.state.amqp, 1); assert.equal(f.state.headerBytes, 8);
  assert.throws(() => verifyTargetArtifacts({ targets: f.targets, runtime: { artifacts: [{ ...f.psql, sha256: 'a'.repeat(64) }] } }));
});

test('a matching management endpoint cannot hide a substituted AMQP instance or malformed frame', async t => {
  const f = await fixture(t); f.state.cluster = 'pinpop-w1-rabbit-substituted';
  await assert.rejects(verifyTargets(f), /^Error: pilot isolated target unconfirmed$/);
  f.state.malformed = true;
  await assert.rejects(verifyTargets(f), /^Error: pilot isolated target unconfirmed$/);
  f.state.malformed = false; f.state.cluster = f.targets.rabbit; f.state.truncated = true;
  await assert.rejects(verifyTargets(f), /^Error: pilot isolated target unconfirmed$/);
});

test('changed runtime binding or binary is rejected before target I/O', async t => {
  const f = await fixture(t);
  for (const modify of [copy => copy.credentials.sessions.reverse(), copy => copy.credentials.targets.owners.reverse(),
    copy => copy.credentials.targets.db.password = 'changed-secret', copy => copy.targets.controlBinding.systemIdentifier = copy.credentials.targets.db.systemIdentifier]) {
    const copy = structuredClone({ credentials: f.credentials, targets: f.targets }); modify(copy);
    await assert.rejects(verifyTargets(copy), /^Error: pilot isolated target unconfirmed$/);
  }
  f.rewrite({ ...f.result, databaseOid: 16385 });
  await assert.rejects(verifyTargets(f), /^Error: pilot isolated target unconfirmed$/);
  assert.equal(f.state.http, 0); assert.equal(f.state.amqp, 0);
});

test('actual query identity mismatch fails even when approved artifact bytes match', async t => {
  const f = await fixture(t); f.rewrite({ ...f.result, systemIdentifier: '9234567890123456789' });
  f.psql.sha256 = sha(readFileSync(f.psql.path));
  f.credentials.targets.db.identity = applicationIdentity(f.credentials.targets, f.credentials.sessions, f.psql);
  f.targets.application = f.credentials.targets.db.identity;
  await assert.rejects(verifyTargets(f), /^Error: pilot isolated target unconfirmed$/);
});
