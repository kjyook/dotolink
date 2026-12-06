import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { describe, expect, it, vi } from 'vitest';
import {
  PHASE_DEVELOPMENT_SERVER,
  PHASE_PRODUCTION_BUILD,
  PHASE_PRODUCTION_SERVER,
  PHASE_EXPORT,
  PHASE_TEST,
} from 'next/constants';
import configureWeb, { createDevelopmentRewrites } from '../../../next.config';

const packageSource = readFileSync(new URL('../../../package.json', import.meta.url), 'utf8');
const repositoryRoot = resolve(
  dirname(fileURLToPath(new URL('../../../next.config.ts', import.meta.url))),
  '../../..',
);

describe('static Web configuration', () => {
  it.each([PHASE_PRODUCTION_BUILD, PHASE_PRODUCTION_SERVER, PHASE_EXPORT, PHASE_TEST, 'unknown'])(
    'keeps static export without rewrite in %s',
    (phase) => {
      const config = configureWeb(phase);
      expect(config.output).toBe('export');
      expect(config.images).toMatchObject({ unoptimized: true });
      expect(config.turbopack?.root).toBe(repositoryRoot);
      expect(config.rewrites).toBeUndefined();
      expect(packageSource).not.toContain('next start');
    },
  );

  it('limits the fixed API rewrite and URL-free proxy diagnostic to development', async () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    try {
      const config = configureWeb(PHASE_DEVELOPMENT_SERVER);
      expect(config.output).toBeUndefined();
      expect(config.compress).toBe(false);
      expect(config.logging).toBe(false);
      expect(await config.rewrites?.()).toEqual({
        beforeFiles: [
          { source: '/api/v1/:path*', destination: 'http://127.0.0.1:8080/api/v1/:path*' },
          { source: '/api/v2/:path*', destination: 'http://127.0.0.1:8080/api/v2/:path*' },
          {
            source: '/archive/:cardId((?!__pinpop-detail-shell__)[^/]+)',
            destination: '/archive/__pinpop-detail-shell__',
          },
        ],
      });
      configureWeb(PHASE_DEVELOPMENT_SERVER);
      console.error(
        'Failed to proxy http://127.0.0.1:8080/api/v1/auth/kakao/callback?code=redaction-sentinel',
        new Error('private-error-sentinel'),
      );
      expect(error).toHaveBeenLastCalledWith('Local API proxy failed');
      console.error(
        'Failed to proxy http://127.0.0.1:8080/api/v2/saved-place-cards/private-card',
        new Error('private-error-sentinel'),
      );
      expect(error).toHaveBeenLastCalledWith('Local API proxy failed');
      console.error('Unrelated development diagnostic');
      expect(error).toHaveBeenLastCalledWith('Unrelated development diagnostic');
    } finally {
      error.mockRestore();
    }
  });

  it('builds an explicit loopback-only development route table for disposable fixtures', () => {
    expect(createDevelopmentRewrites('http://127.0.0.1:43123').beforeFiles).toEqual([
      { source: '/api/v1/:path*', destination: 'http://127.0.0.1:43123/api/v1/:path*' },
      { source: '/api/v2/:path*', destination: 'http://127.0.0.1:43123/api/v2/:path*' },
      {
        source: '/archive/:cardId((?!__pinpop-detail-shell__)[^/]+)',
        destination: '/archive/__pinpop-detail-shell__',
      },
    ]);
    expect(() => createDevelopmentRewrites('https://127.0.0.1:43123')).toThrow();
    expect(() => createDevelopmentRewrites('http://localhost:43123')).toThrow();
    expect(() => createDevelopmentRewrites('http://127.0.0.1:65536')).toThrow();
  });

  it('uses the configured local Compose port and still redacts failed proxy URLs', async () => {
    vi.stubEnv('PINPOP_API_UPSTREAM_ORIGIN', 'http://127.0.0.1:18080');
    const error = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    try {
      const config = configureWeb(PHASE_DEVELOPMENT_SERVER);
      expect(await config.rewrites?.()).toEqual(createDevelopmentRewrites('http://127.0.0.1:18080'));
      console.error('Failed to proxy http://127.0.0.1:18080/api/v1/auth/kakao/callback?code=private-sentinel');
      expect(error).toHaveBeenLastCalledWith('Local API proxy failed');
    } finally {
      error.mockRestore();
      vi.unstubAllEnvs();
    }
  });

  it('rejects remote development upstreams without affecting static production export', () => {
    vi.stubEnv('PINPOP_API_UPSTREAM_ORIGIN', 'https://api.example.test');
    try {
      expect(() => configureWeb(PHASE_DEVELOPMENT_SERVER)).toThrow(/127\.0\.0\.1/);
      expect(configureWeb(PHASE_PRODUCTION_BUILD).rewrites).toBeUndefined();
    } finally {
      vi.unstubAllEnvs();
    }
  });
});

describe('production export verifier', () => {
  function fixture(check: (root: string) => void) {
    const root = mkdtempSync(join(tmpdir(), 'pinpop-static-export-'));
    const write = (path: string, value: unknown) => {
      mkdirSync(dirname(join(root, path)), { recursive: true });
      writeFileSync(join(root, path), typeof value === 'string' ? value : JSON.stringify(value));
    };
    try {
      mkdirSync(join(root, 'scripts'));
      copyFileSync(new URL('../../../scripts/verify-static-export.mjs', import.meta.url), join(root, 'scripts/verify-static-export.mjs'));
      copyFileSync(new URL('../../../next.config.ts', import.meta.url), join(root, 'next.config.ts'));
      write('.env.example', 'PINPOP_API_UPSTREAM_ORIGIN=http://127.0.0.1:18080\n');
      write('package.json', {});
      write('README.md', 'Static export fixture');
      write('src/app/page.tsx', 'export default function Page() { return null; }');
      write('.next/required-server-files.json', { config: { output: 'export' } });
      write('.next/routes-manifest.json', { rewrites: [] });
      write('.next/app-path-routes-manifest.json', {
        '/_global-error/page': '/_global-error', '/_not-found/page': '/_not-found',
        '/announcements/page': '/announcements', '/ops/support/page': '/ops/support',
        '/ops/places/page': '/ops/places',
        '/archive/page': '/archive', '/archive/[cardId]/page': '/archive/[cardId]',
        '/favicon.ico/route': '/favicon.ico', '/me/page': '/me', '/page': '/',
        '/place-candidate-selection/page': '/place-candidate-selection', '/queue/page': '/queue',
        '/url-preview/page': '/url-preview',
      });
      for (const route of ['', 'announcements', 'ops/support', 'ops/places', 'archive', 'archive/__pinpop-detail-shell__', 'me', 'place-candidate-selection', 'queue', 'url-preview']) {
        write(`out/${route ? route + '/' : ''}index.html`, '<html></html>');
      }
      write('out/_next/static/_clientMiddlewareManifest.js', 'self.__MIDDLEWARE_MATCHERS = [];self.__MIDDLEWARE_MATCHERS_CB && self.__MIDDLEWARE_MATCHERS_CB()');
      write('public/auth/kakao/native', '<p>Return to the app</p>');
      write('out/auth/kakao/native', '<p>Return to the app</p>');
      check(root);
    } finally {
      rmSync(root, { recursive: true, force: true });
    }
  }
  function verify(root: string) {
    return spawnSync(process.execPath, [join(root, 'scripts/verify-static-export.mjs')], {
      encoding: 'utf8', timeout: 10_000,
    });
  }
  it('accepts the actual development config while production remains a static export', () => {
    fixture(root => {
      const result = verify(root);
      expect(result.stderr).toBe('');
      expect(result.status).toBe(0);
      expect(result.stdout).toContain('static export contract: pass');
    });
  });
  it.each([
    ['src/app/page.tsx', 'PINPOP_API_UPSTREAM_ORIGIN', 'removed-upstream-env'],
    ['src/app/page.tsx', 'PINPOP_BACKEND_BASE_URL', 'removed-place-env'],
    ['.env.example', 'PINPOP_BACKEND_BASE_URL', 'removed-place-env'],
    ['README.md', 'PINPOP_API_UPSTREAM_ORIGIN', 'removed-upstream-env'],
    ['next.config.ts', 'PINPOP_WEB_PUBLIC_ORIGIN', 'removed-web-origin-env'],
    ['out/index.html', 'PINPOP_API_UPSTREAM_ORIGIN', 'removed-upstream-env'],
    ['out/index.html', 'PINPOP_BACKEND_BASE_URL', 'removed-place-env'],
    ['out/index.html', 'http://127.0.0.1:8080', 'configured-backend-origin'],
  ])('rejects a forbidden marker in %s: %s', (path, marker, rule) => {
    fixture(root => {
      writeFileSync(join(root, path), marker);
      const result = verify(root);
      expect(result.status).toBe(1);
      expect(result.stderr).toContain(`${rule}: ${path}`);
    });
  });
  it.each([
    ['.next/required-server-files.json', { config: { output: 'standalone' } }, 'production-static-config-drift'],
    ['.next/required-server-files.json', { config: { output: 'export', rewrites: [] } }, 'production-static-config-drift'],
    ['.next/routes-manifest.json', { rewrites: [{ source: '/api/:path*', destination: 'http://127.0.0.1:18080/api/:path*' }] }, 'production-rewrite-forbidden'],
  ])('keeps production configuration guard for %s', (path, value, rule) => {
    fixture(root => {
      writeFileSync(join(root, path), JSON.stringify(value));
      const result = verify(root);
      expect(result.status).toBe(1);
      expect(result.stderr).toContain(rule);
    });
  });
});
