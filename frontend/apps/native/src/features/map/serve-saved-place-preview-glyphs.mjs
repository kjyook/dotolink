// Development-only zero-provider renderer fixture. Bind loopback, serve only
// the generated font subset, and expose no filesystem or forwarding endpoint.
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';

const fixture = JSON.parse(
  readFileSync(new URL('./saved-place-preview-glyphs.json', import.meta.url), 'utf8'),
);
const glyphs = Buffer.from(fixture.dataUrl.split(',')[1], 'base64');
createServer((request, response) => {
  if (
    request.method !== 'GET' ||
    !/^\/glyphs\/Noto(?:%20| )Sans(?:%20| )Bold\/\d+-\d+\.pbf$/.test(request.url ?? '')
  ) {
    response.writeHead(404).end();
    return;
  }
  response
    .writeHead(200, {
      'Content-Type': 'application/x-protobuf',
      'Content-Length': glyphs.length,
      'Cache-Control': 'no-store',
    })
    .end(glyphs);
}).listen(8083, '127.0.0.1', () =>
  process.stdout.write('Preview glyphs listening on loopback:8083\n'),
);
