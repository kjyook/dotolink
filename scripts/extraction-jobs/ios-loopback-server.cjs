'use strict';

const http = require('node:http');
const https = require('node:https');
const fs = require('node:fs');

const host = '127.0.0.1';
const port = Number(process.env.PINPOP_SHARE_TEST_PORT ?? '19094');
const extensionGrant = `ppig1_${'a'.repeat(43)}`;


function createLoopbackServer() {
return http.createServer((request, response) => {
  if (request.method !== 'POST' || !['/api/v1/native-share-ingestions', '/api/v2/native-share-ingestions', '/api/v3/native-share-ingestions'].includes(request.url)) {
    response.writeHead(404, { 'cache-control': 'no-store' });
    response.end();
    return;
  }
  if (request.url === '/api/v3/native-share-ingestions' && request.headers['x-pinpop-place-contract'] !== 'neutral-v2') {
    response.writeHead(409, { 'cache-control': 'no-store', 'content-type': 'application/json' });
    response.end(JSON.stringify({ code: 'PLACE_CONTRACT_REQUIRED' }));
    return;
  }
  const authorization = request.headers.authorization;
  const chunks = [];
  let size = 0;
  request.on('data', (chunk) => {
    size += chunk.length;
    if (size > 2048) request.destroy();
    else chunks.push(chunk);
  });
  request.on('end', () => {
    let body;
    try {
      body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
    } catch {
      response.writeHead(400, { 'cache-control': 'no-store' });
      response.end();
      return;
    }
    if (authorization === 'PinPopShare test-delay') {
      setTimeout(() => response.destroy(), 10_000).unref();
      return;
    }
    if (authorization === 'PinPopShare test-redirect') {
      response.writeHead(307, {
        'cache-control': 'no-store',
        location: 'http://127.0.0.1/forbidden-redirect',
      });
      response.end();
      return;
    }
    if (authorization === 'PinPopShare test-too-large') {
      response.writeHead(202, {
        'cache-control': 'no-store',
        'content-length': '9000',
        'content-type': 'application/json',
      });
      response.end('x'.repeat(9000));
      return;
    }
    if (authorization === 'PinPopShare test-unavailable') {
      response.writeHead(503, { 'cache-control': 'no-store', 'content-type': 'application/json' });
      response.end('{}');
      return;
    }
    if (authorization === 'PinPopShare test-hybrid' || authorization === 'PinPopShare test-manual') {
      const expected = authorization === 'PinPopShare test-hybrid' ? 'hybrid-v1' : undefined;
      if (request.url !== '/api/v3/native-share-ingestions' || request.headers['x-pinpop-extraction-completion'] !== expected || Object.keys(body).sort().join(',') !== 'clientRequestId,url') {
        response.writeHead(400, { 'cache-control': 'no-store' }); response.end(); return;
      }
    }
    if (authorization !== 'PinPopShare test-accepted' && authorization !== 'PinPopShare test-hybrid' && authorization !== 'PinPopShare test-manual' && authorization !== `PinPopShare ${extensionGrant}`) {
      response.writeHead(401, { 'cache-control': 'no-store', 'content-type': 'application/json' });
      response.end('{}');
      return;
    }
    response.writeHead(202, {
      'cache-control': 'no-store',
      'content-type': 'application/json',
    });
    response.end(JSON.stringify({
      acceptedAt: '2026-09-15T00:00:00Z',
      clientRequestId: body.clientRequestId,
      schemaVersion: 'native-share-ingestion-receipt.v1',
    }));
    if (authorization === `PinPopShare ${extensionGrant}`) {
      process.stdout.write(`accepted:${String(body.clientRequestId)}\n`);
    }
  });
});

}
// Synthetic TLS-only scenarios used by SwiftPackage on the disposable iOS simulator.
function createSocialFixtureServer(credential) {
  const sources = {
    'tiktok-v1': {checks: 0, posted: null, enabled: [2, 4], url: 'https://www.tiktok.com/@pinpop/photo/1234', grant: 'test-tiktok'},
    'social-v2': {checks: 0, posted: null, enabled: [3, 5], url: 'https://youtu.be/DemoPlace3X?t=12&note=맛집', grant: 'test-youtube'},
  };
  return https.createServer(credential, (request, response) => {
    const write = (status, body, headers = {}) => {
      response.writeHead(status, {'content-type': 'application/json', 'cache-control': 'no-store', ...headers});
      response.end(JSON.stringify(body));
    };
    const selector = request.headers['x-pinpop-source-contract'] ?? 'tiktok-v1';
    if (!Object.hasOwn(sources, selector)) return write(400, {});
    const source = sources[selector];
    if (request.method === 'GET' && request.url === '/api/v3/extraction-source-capabilities') {
      if (request.headers.authorization || request.headers.cookie) return write(400, {});
      source.checks++;
      if (selector === 'social-v2' && source.checks > 1) return write(200, {
        schemaVersion: 'extraction-source-capabilities.v2', tiktokAdmission: 'DISABLED',
        youtubeAdmission: source.enabled.includes(source.checks) ? 'ENABLED' : 'DISABLED',
      }, {'x-pinpop-source-contract': selector});
      return write(200, {schemaVersion: 'extraction-source-capabilities.v1',
        tiktokAdmission: source.enabled.includes(source.checks) ? 'ENABLED' : 'DISABLED'});
    }
    if (request.method !== 'POST' || request.url !== '/api/v3/native-share-ingestions') return write(404, {});
    if (request.headers.authorization !== `PinPopShare ${source.grant}` ||
        request.headers['x-pinpop-place-contract'] !== 'neutral-v2' ||
        request.headers['x-pinpop-source-contract'] !== selector ||
        request.headers['x-pinpop-extraction-completion'] !== 'hybrid-v1') return write(400, {});
    let bytes = '';
    request.setEncoding('utf8');
    request.on('data', chunk => { bytes += chunk; if (bytes.length > 2048) request.destroy(); });
    request.on('end', () => {
      let body;
      try { body = JSON.parse(bytes); } catch { return write(400, {}); }
      if (body?.url !== source.url || typeof body.clientRequestId !== 'string' || Object.keys(body).sort().join(',') !== 'clientRequestId,url') return write(400, {});
      if (source.checks === source.enabled[0] && source.posted === null) {
        source.posted = body.clientRequestId;
        return write(503, {});
      }
      const replays = selector === 'social-v2' ? [4, 5] : [source.enabled[1]];
      if (!replays.includes(source.checks) || body.clientRequestId !== source.posted) return write(409, {});
      return write(202, {schemaVersion: 'native-share-ingestion-receipt.v1',
        clientRequestId: source.posted, acceptedAt: '2026-09-15T00:00:00Z'}, {'x-pinpop-source-contract': selector});
    });
  });
}

function createPolicyFixture(mode) {
  return http.createServer((request, response) => {
    if (request.method !== 'GET' || request.url !== '/api/v1/client-release-policy/ios') {
      response.writeHead(404).end();
      return;
    }
    if (mode === 'timeout') {
      setTimeout(() => response.destroy(), 5_000).unref();
      return;
    }
    response.writeHead(200, {'content-type': 'application/json'});
    if (mode === 'oversized') { response.end(' '.repeat(4_097)); return; }
    response.end(JSON.stringify({schemaVersion: 1, platform: 'IOS', enabled: mode === 'required', revision: 1,
      minimumSupportedVersion: '1.0.4', recommendedVersion: '1.0.10', storeUrl: 'https://apps.apple.com/app/id6819843090'}));
  });
}

module.exports = { createLoopbackServer };
if (require.main === module) {
if (!Number.isSafeInteger(port) || port < 1024 || port > 65535) process.exit(2);
const server = process.env.PINPOP_TIKTOK_FIXTURE_CERT && process.env.PINPOP_TIKTOK_FIXTURE_KEY
  ? createSocialFixtureServer({cert: fs.readFileSync(process.env.PINPOP_TIKTOK_FIXTURE_CERT),
    key: fs.readFileSync(process.env.PINPOP_TIKTOK_FIXTURE_KEY)})
  : createLoopbackServer();
server.listen(port, host, () => process.stdout.write(`ready:${String(port)}\n`));
if (process.env.PINPOP_POLICY_FIXTURE === '1') {
  Promise.all(['required', 'disabled', 'timeout', 'oversized'].map(mode => new Promise(resolve => {
    const policy = createPolicyFixture(mode);
    policy.listen(0, host, () => resolve([mode, `http://${host}:${policy.address().port}`]));
  }))).then(origins => process.stdout.write(`policy:${JSON.stringify(Object.fromEntries(origins))}\n`));
}
for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => server.close(() => process.exit(0)));
}
}
