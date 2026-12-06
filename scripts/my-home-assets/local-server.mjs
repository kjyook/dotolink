import { createServer } from 'node:http';
import { CACHE_CONTROL, MAX_MANIFEST_BYTES, fail, readManifest, verifyImage } from './manifest.mjs';
import { readRegularFile, verifyPackage } from './package.mjs';

export async function servePackage({ root, releaseId, manifestSha256, host = '127.0.0.1', port = 8787 }) {
  if (!['127.0.0.1', '::1', 'localhost', '0.0.0.0'].includes(host)
    || !Number.isInteger(port) || port < 0 || port > 65535) fail('SERVER_BINDING');
  const release = await verifyPackage({ root, releaseId, manifestSha256 });
  const server = createServer({ maxHeaderSize: 4096 }, async (request, response) => {
    const reject = (status, code) => {
      response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', Connection: 'close',
        ...(status === 405 ? { Allow: 'GET, HEAD' } : {}) });
      response.end(JSON.stringify({ error: code }));
    };
    if (!['GET', 'HEAD'].includes(request.method)) return reject(405, 'METHOD');
    if (request.headers.range || request.headers['transfer-encoding']
      || (request.headers['content-length'] !== undefined && request.headers['content-length'] !== '0'))
      return reject(400, 'REQUEST');
    const path = request.url;
    if (typeof path !== 'string' || !path.startsWith('/') || /[%?#\\\x00-\x20]/.test(path)) return reject(400, 'PATH');
    const file = path.slice(1);
    if (!release.files.has(file)) return reject(404, 'NOT_FOUND');
    const record = release.files.get(file);
    try {
      const bytes = await readRegularFile(release.root, file, record?.bytes ?? MAX_MANIFEST_BYTES);
      if (record) verifyImage(bytes, record);
      else readManifest(bytes, { releaseId, manifestSha256 });
      if (request.destroyed || response.destroyed) return;
      response.writeHead(200, { 'Content-Type': record ? 'image/webp' : 'application/json',
        'Content-Length': bytes.length, 'Cache-Control': CACHE_CONTROL, 'X-Content-Type-Options': 'nosniff' });
      response.end(request.method === 'HEAD' ? undefined : bytes);
    } catch { if (!response.destroyed) reject(503, 'ASSET_UNAVAILABLE'); }
  });
  server.requestTimeout = 10000;
  server.headersTimeout = 5000;
  server.keepAliveTimeout = 1000;
  server.maxRequestsPerSocket = 32;
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, () => { server.off('error', reject); resolve(); });
  });
  return { server, address: server.address(), releaseId, manifestSha256,
    close: () => new Promise((resolve, reject) => {
      server.close(error => error ? reject(error) : resolve());
      server.closeAllConnections();
    }) };
}
