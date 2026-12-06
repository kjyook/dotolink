import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, readFile, rm, symlink, writeFile, mkdir } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
import { describe, expect, it } from 'vitest';

const webRoot = fileURLToPath(new URL('../../../', import.meta.url));
const require = createRequire(new URL('../../../package.json', import.meta.url));

describe('local Next development API forwarding', () => {
  it('preserves callback query and 303 Location without logging callback bytes on success or upstream failure', async () => {
    const project = await mkdtemp(join(tmpdir(), 'pinpop-auth-next-'));
    const code = 'synthetic-code-redaction-sentinel';
    const state = 'synthetic-state-redaction-sentinel';
    const location = 'pinpop-dev://auth/kakao/callback#outcome=cancelled&return=me';
    const received: string[] = [];
    const backend = createServer((request, response) => {
      received.push(request.url ?? '');
      response.writeHead(303, { Location: location, 'Cache-Control': 'no-store' });
      response.end();
    });
    let server: ReturnType<typeof spawn> | undefined;
    let output = '';
    try {
      backend.listen(0, '127.0.0.1');
      await once(backend, 'listening');
      const address = backend.address();
      if (address === null || typeof address === 'string')
        throw new Error('fixture address missing');
      // Keep the real fixed rewrite config. Only the child process's TCP target is
      // redirected to this disposable stub, so a developer's port 8080 is untouched.
      const transport = join(project, 'loopback-fixture.cjs');
      await writeFile(
        transport,
        `
        const http = require('node:http');
        const request = http.request;
        http.request = function(options, ...rest) {
          if (options && options.hostname === '127.0.0.1' && Number(options.port) === 8080) {
            options = { ...options, port: ${address.port} };
          }
          return request.call(this, options, ...rest);
        };
      `,
      );
      await mkdir(join(project, 'app'));
      await writeFile(join(project, 'package.json'), JSON.stringify({ private: true }));
      await writeFile(
        join(project, 'app/page.jsx'),
        'export default function Page() { return <p>fixture</p>; }',
      );
      await writeFile(
        join(project, 'app/layout.jsx'),
        'export default function Layout({children}) { return <html><body>{children}</body></html>; }',
      );
      await writeFile(
        join(project, 'next.config.ts'),
        await readFile(join(webRoot, 'next.config.ts')),
      );
      await symlink(join(webRoot, 'node_modules'), join(project, 'node_modules'));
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
          cwd: project,
          env: {
            PATH: process.env.PATH,
            HOME: process.env.HOME,
            NODE_ENV: 'development',
            NEXT_TELEMETRY_DISABLED: '1',
            NODE_OPTIONS: `--require=${transport}`,
          },
          stdio: ['ignore', 'pipe', 'pipe'],
        },
      );
      server.stdout?.on('data', (chunk) => {
        output += String(chunk);
      });
      server.stderr?.on('data', (chunk) => {
        output += String(chunk);
      });
      const deadline = Date.now() + 60_000;
      while (!output.includes('Ready in') && Date.now() < deadline && server.exitCode === null)
        await delay(100);
      expect(output.includes('Ready in'), 'isolated Next dev server became ready').toBe(true);
      const port = /http:\/\/127\.0\.0\.1:(\d+)/.exec(output)?.[1];
      expect(port).toBeDefined();
      const path = `/api/v1/auth/kakao/callback?code=${code}&state=${state}`;
      const response = await fetch(`http://127.0.0.1:${port}${path}`, { redirect: 'manual' });
      expect(response.status).toBe(303);
      expect(response.headers.get('location') === location).toBe(true);
      expect(response.headers.get('cache-control')).toBe('no-store');
      expect(received.length === 1 && received[0] === path).toBe(true);
      await new Promise<void>((resolve, reject) =>
        backend.close((error) => (error ? reject(error) : resolve())),
      );
      const failure = await fetch(`http://127.0.0.1:${port}${path}`, { redirect: 'manual' });
      expect(failure.status).toBe(500);
      await failure.text();
      await delay(250);
      expect(output.includes('Local API proxy failed')).toBe(true);
      for (const sentinel of [code, state, location, path]) {
        expect(
          output.includes(sentinel),
          'development output excludes synthetic callback bytes',
        ).toBe(false);
      }
    } finally {
      if (server && server.exitCode === null) {
        const stopped = once(server, 'exit');
        server.kill('SIGTERM');
        await stopped;
      }
      if (backend.listening) await new Promise<void>((resolve) => backend.close(() => resolve()));
      await rm(project, { recursive: true, force: true });
    }
  }, 90_000);
});
