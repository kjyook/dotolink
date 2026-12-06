import { createServer } from 'node:http';

const port = Number(process.argv.find((value) => value.startsWith('--port='))?.slice(7) ?? '34132');
if (!Number.isInteger(port) || port < 1 || port > 65_535)
  throw new Error('backend double requires a valid port');
const server = createServer((request, response) => {
  if (request.method === 'GET' && request.url === '/api/v1/auth/bootstrap') {
    response.writeHead(404, { 'Cache-Control': 'no-store' });
    response.end();
    return;
  }
  const chunks = [];
  let received = 0;
  request.on('data', (chunk) => {
    received += chunk.length;
    if (received > 16_384) request.destroy();
    else chunks.push(chunk);
  });
  request.on('end', () => {
    const body = JSON.stringify({
      method: request.method,
      target: request.url,
      body: Buffer.concat(chunks).toString('utf8'),
      headers: {
        cookie: request.headers.cookie ?? null,
        origin: request.headers.origin ?? null,
        fetchSite: request.headers['sec-fetch-site'] ?? null,
        csrf: request.headers['x-csrf-token'] ?? null,
        contentType: request.headers['content-type'] ?? null,
        referer: request.headers.referer ?? null,
        hop: request.headers['x-hop'] ?? null,
      },
    });
    response.writeHead(207, {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store',
      Connection: 'x-ReSpOnSe-HoP',
      'X-Response-Hop': 'must-strip',
      'Set-Cookie': '__Host-pinpop_route_proof=kept; Path=/; Secure; HttpOnly; SameSite=Lax',
    });
    response.end(body);
  });
});
server.listen(port, '127.0.0.1');
for (const signal of ['SIGINT', 'SIGTERM'])
  process.once(signal, () => server.close(() => process.exit(0)));
