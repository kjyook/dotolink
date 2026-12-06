import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { copyFile, mkdir, mkdtemp, rm, symlink, writeFile } from 'node:fs/promises';
import { createServer, request as requestHttp } from 'node:http';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { delimiter, dirname, join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { PHASE_DEVELOPMENT_SERVER } from 'next/constants';
import { describe, expect, it } from 'vitest';

import configureWeb, { createDevelopmentRewrites } from '../../../next.config';
import { requestSavedPlaceLibrary } from '../auth/saved-place-library-ux-request/request';

const require = createRequire(new URL('../../../package.json', import.meta.url));
const webRoot = new URL('../../../', import.meta.url);
// Generated dev pages resolve Next's transitive runtime dependencies from the fixture project.
const nextDependencyNodeModules = dirname(dirname(require.resolve('next/package.json')));

describe('saved-place detail local routing', () => {
  it('keeps the UUID visible while serving the sentinel and proxies both API versions', async () => {
    const project = await mkdtemp(join(tmpdir(), 'pinpop-detail-next-'));
    const emptyLibrary = {
      schemaVersion: 'pinpop-saved-place-library.v1',
      query: {
        category: 'ALL',
        favoriteOnly: false,
        execution: 'ALL',
        sort: 'RECENT',
        timeZone: 'Asia/Seoul',
        weekStart: '2026-09-07',
        weekEndExclusive: '2026-09-14',
      },
      library: { activeTotal: 0 },
      counts: { total: 0, pending: 0, thisWeek: 0, visited: 0 },
      items: [],
      page: { limit: 20, nextCursor: null },
    } as const;
    const libraryResponse = {
      schemaVersion: 'pinpop-saved-place-library.v1',
      query: {
        category: 'ALL',
        favoriteOnly: false,
        execution: 'ALL',
        sort: 'RECENT',
        timeZone: 'Asia/Seoul',
        weekStart: '2026-09-07',
        weekEndExclusive: '2026-09-14',
      },
      library: { activeTotal: 1 },
      counts: { total: 1, pending: 1, thisWeek: 0, visited: 0 },
      items: [
        {
          cardId: '19500000-0000-4000-8000-000000000001',
          displayName: '핀팝 카페',
          region: {
            status: 'AVAILABLE',
            code: 'SEOUL',
            label: '서울',
            reason: null,
          },
          address: {
            displayLabel: '서울특별시 마포구 월드컵로 1',
            road: '서울특별시 마포구 월드컵로 1',
            lot: '서울 마포구 합정동 1',
          },
          category: {
            displayLabel: '카페',
            name: '음식점 > 카페',
            groupCode: 'CE7',
            groupName: '카페',
          },
          lastSavedAt: '2026-09-10T03:04:05.123456Z',
          thumbnail: {
            kind: 'SOURCE_PREVIEW',
            url: `https://scontent.cdninstagram.com/${'a'.repeat(32 * 1_024)}/preview.jpg`,
          },
          libraryCategory: 'CAFE',
          displayCategoryLabel: '카페',
          displayKeywords: [],
          executionStatus: 'PENDING',
          visitCount: 0,
          lastVisitedAt: null,
          nextPlannedForDate: null,
          favorite: false,
          keywordCount: 0,
          hasAdditionalKeywords: false,
          revision: 1,
        },
      ],
      page: { limit: 20, nextCursor: null },
    } as const;
    const privateBody = JSON.stringify(libraryResponse);
    const privateBodyLength = Buffer.byteLength(privateBody);
    const compressibleBody = `${JSON.stringify(emptyLibrary)}${' '.repeat(32 * 1_024)}`;
    const compressibleBodyLength = Buffer.byteLength(compressibleBody);
    expect(privateBodyLength).toBeGreaterThanOrEqual(32 * 1_024);
    expect(compressibleBodyLength).toBeGreaterThanOrEqual(32 * 1_024);
    const upstreamRequests: Array<{
      readonly acceptEncoding: string | undefined;
      readonly header: string | undefined;
      readonly method: string | undefined;
      readonly url: string | undefined;
    }> = [];
    const backend = createServer((request, response) => {
      upstreamRequests.push({
        acceptEncoding: request.headers['accept-encoding'],
        header: request.headers['x-pinpop-routing-probe'] as string | undefined,
        method: request.method,
        url: request.url,
      });
      if (request.url === '/api/v2/saved-place-library') {
        const body =
          request.headers['accept-encoding'] === 'gzip, br' ? compressibleBody : privateBody;
        response.writeHead(200, {
          'Content-Type': 'application/json',
          'Content-Length': String(Buffer.byteLength(body)),
          'Cache-Control': 'private, no-store, max-age=0',
          Pragma: 'no-cache',
          'X-Content-Type-Options': 'nosniff',
        });
        response.end(body);
        return;
      }
      response.writeHead(request.url?.startsWith('/api/v1/') ? 201 : 202, {
        'Content-Type': 'text/plain',
      });
      response.end('proxied');
    });
    let next: ReturnType<typeof spawn> | undefined;
    let output = '';
    try {
      backend.listen(0, '127.0.0.1');
      await once(backend, 'listening');
      const backendAddress = backend.address();
      if (backendAddress === null || typeof backendAddress === 'string') {
        throw new Error('Backend fixture address missing');
      }
      const developmentConfig = configureWeb(PHASE_DEVELOPMENT_SERVER);
      expect(developmentConfig.compress).toBe(false);
      await expect(developmentConfig.rewrites?.()).resolves.toEqual(createDevelopmentRewrites());
      const rewrites = createDevelopmentRewrites(`http://127.0.0.1:${backendAddress.port}`);
      await mkdir(join(project, 'app', 'archive', '[cardId]'), { recursive: true });
      await writeFile(join(project, 'package.json'), JSON.stringify({ private: true }));
      await writeFile(
        join(project, 'app', 'layout.jsx'),
        'export default function Layout({children}) { return <html><body>{children}</body></html>; }',
      );
      await writeFile(
        join(project, 'app', 'archive', '[cardId]', 'page.jsx'),
        [
          'export const dynamicParams = false;',
          "export function generateStaticParams() { return [{ cardId: '__pinpop-detail-shell__' }]; }",
          'export default async function Page({params}) { const {cardId} = await params; return <p>{`shell:${cardId}`}</p>; }',
        ].join('\n'),
      );
      await writeFile(
        join(project, 'next.config.mjs'),
        `export default ${JSON.stringify({
          compress: developmentConfig.compress,
          logging: developmentConfig.logging,
        }).replace(/}$/, `, async rewrites() { return ${JSON.stringify(rewrites)}; } }`)};`,
      );
      await symlink(new URL('node_modules', webRoot), join(project, 'node_modules'));
      next = spawn(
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
          cwd: project,
          env: {
            PATH: process.env.PATH,
            HOME: process.env.HOME,
            NODE_PATH: [nextDependencyNodeModules, process.env.NODE_PATH]
              .filter((entry): entry is string => Boolean(entry))
              .join(delimiter),
            NODE_ENV: 'development',
            NEXT_TELEMETRY_DISABLED: '1',
          },
          stdio: ['ignore', 'pipe', 'pipe'],
        },
      );
      next.stdout?.on('data', (chunk) => {
        output += String(chunk);
      });
      next.stderr?.on('data', (chunk) => {
        output += String(chunk);
      });
      const deadline = Date.now() + 60_000;
      while (!output.includes('Ready in') && Date.now() < deadline && next.exitCode === null) {
        await delay(100);
      }
      expect(output.includes('Ready in'), 'isolated Next dev server became ready').toBe(true);
      const port = /http:\/\/127\.0\.0\.1:(\d+)/.exec(output)?.[1];
      expect(port).toBeDefined();
      const origin = `http://127.0.0.1:${port}`;
      const cardId = '10000000-0000-4000-8000-000000000001';

      const detail = await fetch(`${origin}/archive/${cardId}`);
      const detailBody = await detail.text();
      expect(detail.status, `${output}\nresponse: ${detailBody}`).toBe(200);
      expect(detail.url).toBe(`${origin}/archive/${cardId}`);
      expect(detailBody).toContain('shell:__pinpop-detail-shell__');
      const sentinel = await fetch(`${origin}/archive/__pinpop-detail-shell__`);
      expect(sentinel.status).toBe(200);
      expect(await sentinel.text()).toContain('shell:__pinpop-detail-shell__');

      for (const [version, status] of [
        ['v1', 201],
        ['v2', 202],
      ] as const) {
        const response = await fetch(`${origin}/api/${version}/routing-probe?value=kept`, {
          headers: { 'x-pinpop-routing-probe': version },
        });
        expect(response.status).toBe(status);
        expect(await response.text()).toBe('proxied');
      }

      const privateResponse = await fetch(`${origin}/api/v2/saved-place-library`, {
        headers: { 'Accept-Encoding': 'gzip, br' },
      });
      const observedPrivateBody = await privateResponse.text();
      expect(privateResponse.status).toBe(200);
      expect(observedPrivateBody).toBe(compressibleBody);
      expect(Buffer.byteLength(observedPrivateBody)).toBe(compressibleBodyLength);
      expect(privateResponse.headers.get('Content-Length')).toBe(String(compressibleBodyLength));
      expect(privateResponse.headers.get('Content-Type')).toBe('application/json');
      expect(privateResponse.headers.get('Cache-Control')).toBe('private, no-store, max-age=0');
      expect(privateResponse.headers.get('Pragma')).toBe('no-cache');
      expect(privateResponse.headers.get('X-Content-Type-Options')).toBe('nosniff');
      expect(privateResponse.headers.get('Content-Encoding')).toBeNull();

      const originalFetch = globalThis.fetch;
      globalThis.fetch = (input, init) => {
        const relative =
          typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
        return originalFetch(new URL(relative, origin), init);
      };
      try {
        await expect(requestSavedPlaceLibrary({})).resolves.toEqual({
          kind: 'success',
          value: libraryResponse,
        });
      } finally {
        globalThis.fetch = originalFetch;
      }

      expect(upstreamRequests).toEqual([
        {
          acceptEncoding: expect.any(String),
          header: 'v1',
          method: 'GET',
          url: '/api/v1/routing-probe?value=kept',
        },
        {
          acceptEncoding: expect.any(String),
          header: 'v2',
          method: 'GET',
          url: '/api/v2/routing-probe?value=kept',
        },
        {
          acceptEncoding: 'gzip, br',
          header: undefined,
          method: 'GET',
          url: '/api/v2/saved-place-library',
        },
        {
          acceptEncoding: expect.any(String),
          header: undefined,
          method: 'GET',
          url: '/api/v2/saved-place-library',
        },
      ]);
    } finally {
      if (next && next.exitCode === null) {
        const stopped = once(next, 'exit');
        next.kill('SIGTERM');
        await stopped;
      }
      if (backend.listening) {
        await new Promise<void>((resolve) => backend.close(() => resolve()));
      }
      await rm(project, { recursive: true, force: true });
    }
  }, 90_000);

  it('keeps the static edge alive when a browser aborts a proxied response', async () => {
    const project = await mkdtemp(join(tmpdir(), 'pinpop-detail-static-edge-'));
    const script = join(project, 'scripts', 'static-edge-emulator.mjs');
    const backend = createServer((request, response) => {
      response.once('error', () => response.destroy());
      if (request.url !== '/api/v2/slow-detail') {
        response.writeHead(200, { 'Content-Type': 'text/plain' });
        response.end('healthy');
        return;
      }
      response.writeHead(200, { 'Content-Type': 'application/octet-stream' });
      response.write(Buffer.alloc(64 * 1_024));
      let sent = 0;
      const chunks = setInterval(() => {
        if (response.destroyed || sent === 32) {
          clearInterval(chunks);
          if (!response.destroyed) response.end();
          return;
        }
        sent += 1;
        response.write(Buffer.alloc(64 * 1_024));
      }, 2);
      response.once('close', () => clearInterval(chunks));
    });
    const reservation = createServer();
    let edge: ReturnType<typeof spawn> | undefined;
    let output = '';
    try {
      await mkdir(join(project, 'scripts'), { recursive: true });
      await mkdir(join(project, 'out', 'archive'), { recursive: true });
      await copyFile(new URL('../../../scripts/static-edge-emulator.mjs', import.meta.url), script);
      await writeFile(join(project, 'out', 'index.html'), 'edge-ready');
      await writeFile(
        join(project, 'out', 'archive', '__pinpop-detail-shell__.html'),
        'detail-shell',
      );

      backend.listen(0, '127.0.0.1');
      reservation.listen(0, '127.0.0.1');
      await Promise.all([once(backend, 'listening'), once(reservation, 'listening')]);
      const backendAddress = backend.address();
      const edgeAddress = reservation.address();
      if (
        backendAddress === null ||
        typeof backendAddress === 'string' ||
        edgeAddress === null ||
        typeof edgeAddress === 'string'
      ) {
        throw new Error('Loopback fixture address missing');
      }
      const edgePort = edgeAddress.port;
      await new Promise<void>((resolve) => reservation.close(() => resolve()));
      edge = spawn(
        process.execPath,
        [script, `--port=${edgePort}`, `--backend-port=${backendAddress.port}`],
        { cwd: project, stdio: ['ignore', 'pipe', 'pipe'] },
      );
      edge.stdout?.on('data', (chunk) => {
        output += String(chunk);
      });
      edge.stderr?.on('data', (chunk) => {
        output += String(chunk);
      });

      const origin = `http://127.0.0.1:${edgePort}`;
      const readyDeadline = Date.now() + 10_000;
      let becameReady = false;
      while (Date.now() < readyDeadline && edge.exitCode === null) {
        try {
          const ready = await fetch(origin);
          if (ready.status === 200) {
            await ready.arrayBuffer();
            becameReady = true;
            break;
          }
        } catch {
          await delay(20);
        }
      }
      expect(becameReady, output).toBe(true);
      expect(edge.exitCode, output).toBeNull();

      await new Promise<void>((resolve, reject) => {
        const request = requestHttp(`${origin}/api/v2/slow-detail`, (response) => {
          response.once('data', () => {
            response.destroy();
            resolve();
          });
          response.once('error', (error: NodeJS.ErrnoException) => {
            if (error.code === 'ECONNRESET') resolve();
            else reject(error);
          });
        });
        request.once('error', reject);
        request.end();
      });
      await delay(100);

      expect(edge.exitCode, output).toBeNull();
      const afterAbort = await fetch(`${origin}/api/v2/health`);
      expect(afterAbort.status).toBe(200);
      expect(await afterAbort.text()).toBe('healthy');
    } finally {
      if (reservation.listening) {
        await new Promise<void>((resolve) => reservation.close(() => resolve()));
      }
      if (edge && edge.exitCode === null) {
        const stopped = once(edge, 'exit');
        edge.kill('SIGTERM');
        await stopped;
      }
      if (backend.listening) {
        await new Promise<void>((resolve) => backend.close(() => resolve()));
      }
      await rm(project, { recursive: true, force: true });
    }
  }, 15_000);
});
