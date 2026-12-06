interface Server {
  listen(port: number, host: string, ready: () => void): void;
  once(event: 'error', listener: (error: Error) => void): void;
  address(): { port: number } | string | null;
  close(done: () => void): void;
}
interface Incoming {
  method?: string;
  url?: string;
  headers: Record<string, string | string[] | undefined>;
}
interface Outgoing {
  writeHead(status: number, headers?: Record<string, string>): void;
  setHeader(name: string, value: string): void;
  write(body: string): void;
  end(body?: string): void;
}
const { createServer } = require('node:http') as {
  createServer(handler: (request: Incoming, response: Outgoing) => void): Server;
};
import { afterAll, beforeAll, expect, it } from 'vitest';
import { IOS_APP_STORE_URL } from '@pinpop/shared';
import { requestClientReleasePolicy } from './policy-request';
let server: Server,
  origin: string,
  mode = 'ok',
  hits = 0;
let headers: Record<string, string | string[] | undefined> = {};
const policy = {
  schemaVersion: 1,
  platform: 'IOS',
  enabled: false,
  revision: 0,
  minimumSupportedVersion: '1.0.3',
  recommendedVersion: '1.0.4',
  storeUrl: IOS_APP_STORE_URL,
};
beforeAll(async () => {
  server = createServer((req, res) => {
    hits++;
    headers = req.headers;
    expect(req.method).toBe('GET');
    expect(req.url).toBe('/api/v1/client-release-policy/ios');
    if (mode === 'redirect') {
      res.writeHead(302, { Location: origin + '/redirect-target' });
      res.end();
      return;
    }
    if (mode === 'missing') {
      res.writeHead(404);
      res.end();
      return;
    }
    res.setHeader('Content-Type', mode === 'mime' ? 'text/plain' : 'application/json');
    if (mode === 'oversize') {
      res.write(' '.repeat(4097));
      res.end(JSON.stringify(policy));
      return;
    }
    res.end(mode === 'invalid' ? '{}' : JSON.stringify(policy));
  });
  await new Promise<void>((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', resolve);
  });
  const address = server.address();
  if (!address || typeof address === 'string') throw Error('address');
  origin = `http://127.0.0.1:${address.port}`;
});
afterAll(async () => {
  await new Promise<void>((resolve) => server.close(() => resolve()));
});
it('actual loopback GET has no credentials, version, device identifiers or auth requester', async () => {
  mode = 'ok';
  expect(await requestClientReleasePolicy(origin, fetch, new AbortController().signal)).toEqual(
    policy,
  );
  for (const key of ['authorization', 'cookie', 'x-app-version', 'x-device-id'])
    expect(headers[key]).toBeUndefined();
});
it.each(['redirect', 'missing', 'mime', 'oversize', 'invalid'])(
  'rejects %s without following redirects',
  async (value) => {
    mode = value;
    const before = hits;
    await expect(
      requestClientReleasePolicy(origin, fetch, new AbortController().signal),
    ).rejects.toThrow();
    expect(hits - before).toBe(1);
  },
);
