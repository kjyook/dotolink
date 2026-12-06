import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';

const port = Number(process.argv.find((value) => value.startsWith('--port='))?.slice(7));
if (!Number.isInteger(port) || port < 1 || port > 65_535)
  throw new Error('place candidate v3 backend double requires a valid port');

const strictV3Response = await readFile(
  new URL(
    '../../../packages/shared/src/place-resolution/fixtures/place-resolution-v3-disabled-cache.json',
    import.meta.url,
  ),
  'utf8',
);
const responses = new Map([
  [JSON.stringify({ url: 'https://www.instagram.com/p/DemoPlace0X/' }), strictV3Response],
]);
const csrf = 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const access = 'pp_at_v1.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const authProblem = (code, status, retryable) => JSON.stringify({
  type: 'https://pinpop.example/problems/auth',
  title: 'Authentication request failed',
  status,
  code,
  retryable,
});
for (const [shortcode, fixture] of [
  ['HeroTitle001', 'hero-source-title'],
  ['HeroCaption001', 'hero-caption-excerpt'],
  ['HeroFallback001', 'hero-existing-fallback'],
]) {
  responses.set(JSON.stringify({ url: `https://www.instagram.com/p/${shortcode}/` }),
    await readFile(new URL(`../e2e/place-candidate-selection-v3/fixtures/${fixture}.json`, import.meta.url), 'utf8'));
}

function end(response, status, headers = {}, body = '') {
  response.writeHead(status, { 'Cache-Control': 'no-store', ...headers });
  response.end(body);
}

const server = createServer((request, response) => {
  if (request.method === 'GET' && request.url === '/api/v1/auth/bootstrap?channel=web') {
    end(response, 200, { 'Content-Type': 'application/json; charset=utf-8' }, JSON.stringify({
      schemaVersion: '1',
      provider: 'kakao',
      enabled: true,
      policy: {
        termsVersion: '2026-08-01',
        privacyVersion: '2026-08-01',
        termsPath: '/legal/terms/2026-08-01',
        privacyPath: '/legal/privacy/2026-08-01',
      },
      channelReady: true,
    }));
    return;
  }
  if (request.method === 'GET' && request.url === '/api/v1/auth/signup-continuations/current') {
    end(response, 401, { 'Content-Type': 'application/problem+json' },
      authProblem('AUTH_SIGNUP_CONTINUATION_INVALID', 401, false));
    return;
  }
  if (request.method === 'GET' && request.url === '/api/v1/auth/me') {
    if (!request.headers.cookie?.includes(`__Host-pinpop_access=${access}`)) {
      end(response, 401, { 'Content-Type': 'application/problem+json' },
        authProblem('AUTH_ACCESS_MISSING', 401, true));
      return;
    }
    end(response, 200, { 'Content-Type': 'application/json; charset=utf-8' }, JSON.stringify({
      schemaVersion: '1', state: 'authenticated', provider: 'kakao',
      policyAcceptanceRequired: false,
    }));
    return;
  }
  if (request.method !== 'POST' || request.url !== '/api/v2/place-candidate-resolutions') {
    end(response, 404);
    return;
  }

  const chunks = [];
  let received = 0;
  request.on('data', (chunk) => {
    received += chunk.length;
    if (received > 4_096) request.destroy();
    else chunks.push(chunk);
  });
  request.on('end', () => {
    const body = Buffer.concat(chunks).toString('utf8');
    const valid =
      responses.has(body) &&
      request.headers.accept === 'application/json, application/problem+json' &&
      request.headers['content-type'] === 'application/json' &&
      request.headers.authorization === undefined &&
      request.headers.cookie?.includes(`__Host-pinpop_access=${access}`) &&
      request.headers.cookie?.includes(`__Host-pinpop_csrf=${csrf}`) &&
      request.headers['x-pinpop-csrf'] === csrf;
    if (!valid) {
      end(response, 400, { 'Content-Type': 'application/problem+json' });
      return;
    }
    end(response, 200, { 'Content-Type': 'application/json; charset=utf-8' }, responses.get(body));
  });
});

server.listen(port, '127.0.0.1');
for (const signal of ['SIGINT', 'SIGTERM'])
  process.once(signal, () => server.close(() => process.exit(0)));
