import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import type { NextConfig } from 'next';
import { PHASE_DEVELOPMENT_SERVER } from 'next/constants';

const LOCAL_BACKEND_ORIGIN = 'http://127.0.0.1:8080';
const LOOPBACK_ORIGIN = /^http:\/\/127\.0\.0\.1:([1-9]\d{0,4})$/;
const REPOSITORY_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '../../..');

export function createDevelopmentRewrites(backendOrigin = LOCAL_BACKEND_ORIGIN, naverJobs = false) {
  const match = LOOPBACK_ORIGIN.exec(backendOrigin);
  if (match === null || Number(match[1]) > 65_535) {
    throw new Error('Development backend origin must be a numeric 127.0.0.1 HTTP origin');
  }
  return {
    beforeFiles: [
      { source: '/api/v1/:path*', destination: `${backendOrigin}/api/v1/:path*` },
      { source: '/api/v2/:path*', destination: `${backendOrigin}/api/v2/:path*` },
      ...(naverJobs ? [{ source: '/api/v3/:path+', destination: `${backendOrigin}/api/v3/:path+` }] : []),
      {
        source: '/archive/:cardId((?!__pinpop-detail-shell__)[^/]+)',
        destination: '/archive/__pinpop-detail-shell__',
      },
    ],
  };
}

const nextConfig: NextConfig = {
  output: 'export',
  images: { unoptimized: true },
  transpilePackages: ['@pinpop/design-system', '@pinpop/shared'],
  turbopack: {
    root: REPOSITORY_ROOT,
    ...(process.env.NODE_ENV === 'production'
      ? {
          resolveAlias: {
            '@/features/place-candidate-selection/dev-fixtures':
              './src/features/place-candidate-selection/dev-fixtures.production.ts',
          },
        }
      : {}),
  },
};

export default function configureWeb(phase: string): NextConfig {
  if (phase !== PHASE_DEVELOPMENT_SERVER) return nextConfig;
  const rewrites = createDevelopmentRewrites(
    process.env.PINPOP_API_UPSTREAM_ORIGIN ??
      process.env.PINPOP_BACKEND_BASE_URL ??
      LOCAL_BACKEND_ORIGIN,
    process.env.NEXT_PUBLIC_PINPOP_PLACE_PROFILE === 'NAVER_V1',
  );

  // Next's proxy error bypasses `logging: false` and includes the full target URL.
  // Redact that diagnostic at its source before console transports retain it.
  if (!('__pinpopLocalProxyRedacted' in console.error)) {
    const error = console.error;
    console.error = Object.assign(
      (...args: Parameters<typeof console.error>) => {
        if (
          typeof args[0] === 'string' &&
          /^Failed to proxy http:\/\/127\.0\.0\.1:\d{1,5}\/api\/v[123]\//.test(args[0])
        ) {
          error('Local API proxy failed');
          return;
        }
        error(...args);
      },
      { __pinpopLocalProxyRedacted: true },
    );
  }

  const development = { ...nextConfig };
  delete development.output;
  return {
    ...development,
    // Preserve the Backend's canonical Content-Length for strict private API
    // clients. Browser fetch exposes decoded bytes, so Next compression would
    // make the upstream wire length differ from the body those clients read.
    compress: false,
    logging: false,
    async rewrites() {
      return rewrites;
    },
  };
}
