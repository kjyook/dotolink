import { createReadStream } from 'node:fs';
import { lstat, realpath } from 'node:fs/promises';
import { createServer, request as requestBackend } from 'node:http';
import { extname, isAbsolute, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../out/', import.meta.url));
const rootRealPath = await realpath(root);
const numberArgument = (name, fallback) => {
  const raw = process.argv.find((value) => value.startsWith(`--${name}=`))?.slice(name.length + 3);
  const value = Number(raw ?? fallback);
  if (!Number.isInteger(value) || value < 1 || value > 65_535)
    throw new Error(`${name} must be a valid port`);
  return value;
};
const port = numberArgument('port', 34_131);
const backendPort = numberArgument('backend-port', 34_132);
const expectedHost = `127.0.0.1:${port}`;
const detailShell = join(root, 'archive', '__pinpop-detail-shell__.html');
const contentTypes = new Map([
  ['.css', 'text/css; charset=utf-8'],
  ['.html', 'text/html; charset=utf-8'],
  ['.js', 'text/javascript; charset=utf-8'],
  ['.json', 'application/json; charset=utf-8'],
  ['.map', 'application/json; charset=utf-8'],
  ['.otf', 'font/otf'],
  ['.png', 'image/png'],
  ['.svg', 'image/svg+xml'],
  ['.txt', 'text/plain; charset=utf-8'],
  ['.webp', 'image/webp'],
  ['.woff', 'font/woff'],
  ['.woff2', 'font/woff2'],
]);
const hopByHop = new Set([
  'connection',
  'keep-alive',
  'proxy-authenticate',
  'proxy-authorization',
  'te',
  'trailer',
  'transfer-encoding',
  'upgrade',
]);

function hopByHopNames(headers) {
  const names = new Set(hopByHop);
  const connection = headers.connection;
  for (const value of Array.isArray(connection) ? connection : [connection]) {
    if (typeof value !== 'string') continue;
    for (const token of value.split(',')) {
      const name = token.trim().toLowerCase();
      if (name !== '') names.add(name);
    }
  }
  return names;
}

function endEmpty(response, status, headers = {}) {
  if (response.destroyed || response.writableEnded) return;
  response.writeHead(status, {
    'Cache-Control': 'no-store',
    'Referrer-Policy': 'no-referrer',
    ...headers,
  });
  response.end();
}

function candidates(pathname) {
  if (pathname === '/') return [join(root, 'index.html')];
  const relativePath = pathname.slice(1);
  if (extname(relativePath) !== '') return [join(root, relativePath)];
  if (pathname === '/auth/kakao/native') return [join(root, relativePath)];
  return [join(root, `${relativePath}.html`), join(root, relativePath, 'index.html')];
}

async function safeFile(pathname) {
  for (const candidate of candidates(pathname)) {
    const fromRoot = relative(root, candidate);
    if (fromRoot === '' || fromRoot.startsWith('..') || isAbsolute(fromRoot)) continue;
    try {
      const entry = await lstat(candidate);
      if (!entry.isFile() || entry.isSymbolicLink()) continue;
      const resolved = await realpath(candidate);
      const resolvedFromRoot = relative(rootRealPath, resolved);
      if (!resolvedFromRoot.startsWith('..') && !isAbsolute(resolvedFromRoot)) return resolved;
    } catch {
      // Missing and non-file candidates are identical here.
    }
  }
  return null;
}

function proxyApi(request, response) {
  const headers = {};
  const requestHopByHop = hopByHopNames(request.headers);
  for (const [name, value] of Object.entries(request.headers)) {
    const lower = name.toLowerCase();
    if (
      lower === 'host' ||
      lower === 'referer' ||
      requestHopByHop.has(lower) ||
      value === undefined
    )
      continue;
    headers[name] = value;
  }
  headers.host = `127.0.0.1:${backendPort}`;
  let backendResponse = null;
  let upstream = null;
  const closeUpstream = () => {
    if (upstream !== null && !upstream.destroyed) upstream.destroy();
    if (backendResponse !== null && !backendResponse.destroyed) {
      backendResponse.destroy();
    }
  };
  const failProxy = () => {
    if (response.destroyed || response.writableEnded) return;
    if (response.headersSent) response.destroy();
    else endEmpty(response, 502);
  };
  upstream = requestBackend(
    {
      hostname: '127.0.0.1',
      port: backendPort,
      method: request.method,
      path: request.url,
      headers,
    },
    (receivedResponse) => {
      backendResponse = receivedResponse;
      if (response.destroyed || response.writableEnded) {
        receivedResponse.destroy();
        return;
      }
      const responseHeaders = {};
      const responseHopByHop = hopByHopNames(receivedResponse.headers);
      for (const [name, value] of Object.entries(receivedResponse.headers)) {
        if (!responseHopByHop.has(name.toLowerCase()) && value !== undefined)
          responseHeaders[name] = value;
      }
      receivedResponse.once('error', failProxy);
      receivedResponse.once('aborted', failProxy);
      response.writeHead(receivedResponse.statusCode ?? 502, responseHeaders);
      receivedResponse.pipe(response);
    },
  );
  const clientSocket = response.socket;
  const closeClientSocket = () => {
    closeUpstream();
    if (clientSocket !== null && !clientSocket.destroyed) clientSocket.destroy();
  };
  request.once('aborted', closeUpstream);
  request.once('error', closeUpstream);
  response.once('finish', () => clientSocket?.off('error', closeClientSocket));
  response.once('close', closeUpstream);
  response.once('error', closeUpstream);
  clientSocket?.once('error', closeClientSocket);
  clientSocket?.once('close', () => clientSocket.off('error', closeClientSocket));
  upstream.once('error', failProxy);
  request.pipe(upstream);
}

async function serveFile(request, response, file, pathname, detail = false) {
  try {
    const entry = await lstat(file);
    if (!entry.isFile() || entry.isSymbolicLink()) return endEmpty(response, 404);
  } catch {
    return endEmpty(response, 404);
  }
  const nativeFallback = pathname === '/auth/kakao/native';
  const type = nativeFallback
    ? 'text/html; charset=utf-8'
    : (contentTypes.get(extname(file).toLowerCase()) ?? 'application/octet-stream');
  const headers = { 'Cache-Control': 'no-store', 'Content-Type': type };
  if (detail || nativeFallback || pathname === '/announcements' || pathname === '/ops/support' || pathname === '/ops/places')
    headers['Referrer-Policy'] = 'no-referrer';
  if (nativeFallback)
    Object.assign(headers, { Pragma: 'no-cache', 'Content-Security-Policy': "default-src 'none'" });
  response.writeHead(200, headers);
  if (request.method === 'HEAD') return response.end();
  createReadStream(file).pipe(response);
}

const server = createServer(async (request, response) => {
  if (request.headers.host !== expectedHost) return endEmpty(response, 421);
  const rawTarget = request.url ?? '/';
  if (!rawTarget.startsWith('/') || rawTarget.startsWith('//') || rawTarget.includes('#'))
    return endEmpty(response, 400);
  const queryIndex = rawTarget.indexOf('?');
  const rawPath = queryIndex === -1 ? rawTarget : rawTarget.slice(0, queryIndex);
  const rawQuery = queryIndex === -1 ? '' : rawTarget.slice(queryIndex + 1);
  if (rawPath.startsWith('/api/v3/')) {
    if (rawPath === '/api/v3/') return endEmpty(response, 404);
    try {
      const decoded = decodeURIComponent(rawPath);
      if (decoded.includes('//') || /[\\\x00-\x20]|(?:^|\/)\.\.?($|\/)/u.test(decoded))
        return endEmpty(response, 400);
    } catch {
      return endEmpty(response, 400);
    }
    return proxyApi(request, response);
  }
  if (rawPath.startsWith('/api/v1/') || rawPath.startsWith('/api/v2/'))
    return proxyApi(request, response);
  if (request.method !== 'GET' && request.method !== 'HEAD')
    return endEmpty(response, 405, { Allow: 'GET, HEAD' });
  if (rawPath === '/archive') {
    const file = await safeFile('/archive');
    return file === null ? endEmpty(response, 404) : serveFile(request, response, file, '/archive');
  }
  if (rawPath.startsWith('/archive/')) {
    const rawSegment = rawPath.slice('/archive/'.length);
    if (rawSegment === '' || rawSegment.includes('/') || rawQuery !== '')
      return endEmpty(response, 404);
    let decoded;
    try {
      decoded = decodeURIComponent(rawSegment);
    } catch {
      return endEmpty(response, 400);
    }
    if (decoded.includes('\\') || decoded.includes('\0')) return endEmpty(response, 404);
    return serveFile(request, response, detailShell, rawPath, true);
  }
  let pathname;
  try {
    pathname = decodeURIComponent(rawPath);
    if (pathname.includes('\0') || pathname.includes('\\')) throw new Error('invalid path');
  } catch {
    return endEmpty(response, 400);
  }
  if (pathname === '/api' || pathname.startsWith('/api/')) return endEmpty(response, 404);
  const file = await safeFile(pathname);
  return file === null ? endEmpty(response, 404) : serveFile(request, response, file, pathname);
});

server.listen(port, '127.0.0.1');
for (const signal of ['SIGINT', 'SIGTERM'])
  process.once(signal, () => server.close(() => process.exit(0)));
