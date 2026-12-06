import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, mkdir, copyFile, rm, symlink, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import assert from 'node:assert/strict';
import test from 'node:test';
import { functionsFor as devFunctions } from '../../../../../infra/aws-dev/static-web-edge/functions.mjs';
import { HOST } from '../../../../../infra/aws-dev/static-web-edge/media.mjs';
import { invoke, testManifest } from '../../../../../infra/aws-dev/static-web-edge/tests/edge.mjs';
import {
  functionsFor as prodFunctions,
  SCREENS,
  SHELL,
  ASSOCIATIONS,
  contentType,
} from '../../../../../infra/aws-prod/static-web-edge/functions.mjs';
import { objectKey } from '../../../../../infra/aws-dev/static-web-edge/publication.mjs';

const release = 'a'.repeat(40);
const jobPath = '/api/v3/extraction-jobs';
const jobId = '8d959f5c-e07b-45ca-a549-0818e653639a';
const source = 'https://www.instagram.com/p/ABCDE/';
const webRoot = fileURLToPath(new URL('../../', import.meta.url));
const require = createRequire(new URL('../../package.json', import.meta.url));

test('dev and production edge programs preserve v3 Job routing, cookies, Origin, CSRF and query', () => {
  const prodHost = 'app.production.example.com';
  const docs = [...Object.values(SCREENS), SHELL];
  const legal = ['legal/terms/2026-10-01.html', 'legal/privacy/2026-10-01.html'];
  const manifest = {
    release,
    entries: [...docs, ...ASSOCIATIONS, 'auth/kakao/native', ...legal].map((path) => ({
      path,
      key: objectKey(release, path),
      sha256: 'b'.repeat(64),
      contentType: contentType(path),
      contentEncoding: null,
      websiteRedirectLocation: null,
      kind: docs.includes(path) ? 'document' : 'public',
    })),
  };
  for (const [host, program] of [
    [HOST, devFunctions(testManifest(release)).api],
    [prodHost, prodFunctions(manifest, prodHost).functions.api],
  ]) {
    for (const [uri, method, querystring] of [
      [jobPath, 'POST', {}],
      [jobPath, 'GET', { limit: { value: '10' } }],
      [`${jobPath}/${jobId}/result`, 'GET', {}],
    ]) {
      const request = {
        uri,
        method,
        querystring,
        cookies: { session: { value: 'synthetic-session' } },
        headers: {
          host: { value: host },
          origin: { value: `https://${host}` },
          referer: { value: source },
          'x-pinpop-csrf': { value: 'synthetic-csrf' },
          'x-pinpop-place-contract': { value: 'neutral-v2' },
        },
      };
      const expected = structuredClone(request);
      delete expected.headers.referer;
      assert.deepEqual(invoke(program, { request }), expected);
    }
    const response = invoke(program, {
      request: {
        uri: '/api/v3/%2e%2e/extraction-jobs',
        method: 'GET',
        headers: { host: { value: host } },
        querystring: {},
        cookies: {},
      },
    });
    assert.equal(response.statusCode, 400);
    assert.equal(response.headers['cache-control'].value, 'no-store');
  }
});

test(
  'actual Next dev forwards v3 descendants and redacts private paths and query on proxy failure',
  { timeout: 60_000 },
  async () => {
    const directory = await mkdtemp(join(tmpdir(), 'pinpop-ocr-next-'));
    const privatePath = `${jobPath}/${jobId}/result?trace=synthetic-private-query`;
    let forwarded;
    const backend = createServer((request, response) => {
      forwarded = { path: request.url, headers: request.headers };
      response.writeHead(200, {
        'Content-Type': 'application/json',
        'Cache-Control': 'private, no-store',
      });
      response.end('{}');
    });
    let server;
    let output = '';
    try {
      backend.listen(0, '127.0.0.1');
      await once(backend, 'listening');
      await mkdir(join(directory, 'app'));
      await writeFile(join(directory, 'package.json'), '{"private":true}');
      await writeFile(
        join(directory, 'app/page.jsx'),
        'export default function Page() { return <p>fixture</p>; }',
      );
      await writeFile(
        join(directory, 'app/layout.jsx'),
        'export default function Layout({children}) { return <html><body>{children}</body></html>; }',
      );
      await copyFile(join(webRoot, 'next.config.ts'), join(directory, 'next.config.ts'));
      await symlink(join(webRoot, 'node_modules'), join(directory, 'node_modules'));
      server = spawn(
        process.execPath,
        [
          require.resolve('next/dist/bin/next'),
          'dev',
          '--webpack',
          '--hostname',
          '127.0.0.1',
          '--port',
          '0',
        ],
        {
          cwd: directory,
          env: {
            PATH: process.env.PATH,
            HOME: process.env.HOME,
            NODE_ENV: 'development',
            NEXT_TELEMETRY_DISABLED: '1',
            NEXT_PUBLIC_PINPOP_PLACE_PROFILE: 'NAVER_V1',
            PINPOP_API_UPSTREAM_ORIGIN: `http://127.0.0.1:${backend.address().port}`,
          },
          stdio: ['ignore', 'pipe', 'pipe'],
        },
      );
      server.stdout.on('data', (chunk) => {
        output += chunk;
      });
      server.stderr.on('data', (chunk) => {
        output += chunk;
      });
      const deadline = Date.now() + 20_000;
      while (!output.includes('Ready in') && Date.now() < deadline && server.exitCode === null)
        await delay(100);
      const origin = /http:\/\/127\.0\.0\.1:\d+/.exec(output)?.[0];
      assert.ok(
        origin && output.includes('Ready in'),
        'isolated Next development server became ready',
      );
      const headers = {
        cookie: 'session=synthetic',
        origin,
        'x-pinpop-csrf': 'synthetic',
        'x-pinpop-place-contract': 'neutral-v2',
      };
      const response = await fetch(origin + privatePath, { headers });
      assert.equal(response.status, 200);
      assert.equal(response.headers.get('cache-control'), 'private, no-store');
      await response.text();
      assert.equal(forwarded.path, privatePath);
      for (const [key, value] of Object.entries(headers))
        assert.equal(forwarded.headers[key], value);
      backend.close();
      await once(backend, 'close');
      const failed = await fetch(origin + privatePath);
      assert.equal(failed.status, 500);
      await failed.text();
      assert.match(output, /Local API proxy failed/u);
      assert.equal(output.includes(jobId), false);
      assert.equal(output.includes('synthetic-private-query'), false);
    } finally {
      if (server && server.exitCode === null) {
        const exited = once(server, 'exit');
        server.kill('SIGTERM');
        await exited;
      }
      if (backend.listening) {
        backend.close();
        await once(backend, 'close');
      }
      await rm(directory, { recursive: true, force: true });
    }
  },
);
