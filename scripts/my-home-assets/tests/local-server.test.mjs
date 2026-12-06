import { test } from 'node:test';
import assert from 'node:assert/strict';
import { request } from 'node:http';
import { readFile, symlink, unlink, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { fixture } from './package.test.mjs';
import { packRelease } from '../package.mjs';
import { servePackage } from '../local-server.mjs';
import { CACHE_CONTROL } from '../manifest.mjs';

function fetchRaw(port, path, { method = 'GET', headers = {} } = {}) {
  return new Promise((resolve, reject) => {
    const req = request({ hostname: '127.0.0.1', port, path, method, headers, agent: false }, response => {
      const chunks = []; response.on('data', value => chunks.push(value));
      response.on('end', () => resolve({ status: response.statusCode, headers: response.headers, body: Buffer.concat(chunks) }));
    });
    req.on('error', reject); req.end();
  });
}

test('serves exactly pinned manifest and original bytes with CDN path/headers and HEAD parity', async t => {
  const input = await fixture(t), release = await packRelease(input);
  const server = await servePackage({ ...input, port: 0 }); t.after(() => server.close());
  const port = server.address.port, manifest = await fetchRaw(port, `/my-home/${input.releaseId}/manifest.json`);
  assert.equal(manifest.status, 200); assert.deepEqual(manifest.body, release.bytes);
  assert.equal(manifest.headers['cache-control'], CACHE_CONTROL);
  const file = [...release.files.keys()][0], response = await fetchRaw(port, `/${file}`);
  assert.deepEqual(response.body, await readFile(join(input.root, file))); assert.equal(response.headers['content-type'], 'image/webp');
  const head = await fetchRaw(port, `/${file}`, { method: 'HEAD' });
  assert.equal(head.status, 200); assert.equal(head.body.length, 0);
  assert.equal(head.headers['content-length'], response.headers['content-length']);
});

test('does not serve source, furniture, traversal, encoded aliases, queries, ranges or writes', async t => {
  const input = await fixture(t); await packRelease(input);
  const server = await servePackage({ ...input, port: 0 }); t.after(() => server.close()); const port = server.address.port;
  for (const path of ['/../secret', '/my-home/my-home-v2-r1/../../secret', '/.git/config', '/release.json',
    '/my-home/my-home-v2-r1/furniture.bed.webp', '/my-home/my-home-v2-r1/'])
    assert.equal((await fetchRaw(port, path)).status, 404);
  for (const path of ['/my-home/%2e%2e/secret', '/%252e%252e/secret', '/my-home/my-home-v2-r1/manifest.json?x=1'])
    assert.equal((await fetchRaw(port, path)).status, 400);
  const path = `/my-home/${input.releaseId}/manifest.json`;
  assert.equal((await fetchRaw(port, path, { method: 'PUT' })).status, 405);
  assert.equal((await fetchRaw(port, path, { headers: { Range: 'bytes=0-1' } })).status, 400);
});

test('replacement, corruption and symlinks after startup fail without exposing target bytes', async t => {
  const input = await fixture(t), release = await packRelease(input);
  const server = await servePackage({ ...input, port: 0 }); t.after(() => server.close());
  const file = [...release.files.keys()][0], target = join(input.root, file), bytes = await readFile(target);
  await writeFile(target, Buffer.alloc(bytes.length));
  assert.equal((await fetchRaw(server.address.port, `/${file}`)).status, 503);
  await unlink(target); const privateFile = join(input.directory, 'private'); await writeFile(privateFile, 'private fixture');
  await symlink(privateFile, target);
  const result = await fetchRaw(server.address.port, `/${file}`);
  assert.equal(result.status, 503); assert.ok(!result.body.includes(Buffer.from('private fixture')));
});

test('rejects unsafe bind settings and releases its owned listener on close', async t => {
  const input = await fixture(t); await packRelease(input);
  await assert.rejects(servePackage({ ...input, host: '8.8.8.8' }), /SERVER_BINDING/);
  const first = await servePackage({ ...input, port: 0 }), port = first.address.port;
  await first.close();
  const second = await servePackage({ ...input, port }); await second.close();
});
