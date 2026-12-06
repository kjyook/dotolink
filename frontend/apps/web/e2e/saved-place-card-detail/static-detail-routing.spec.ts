import { expect, test } from '@playwright/test';
import { request as rawHttpRequest } from 'node:http';

const first = '018f1d2a-3b4c-7def-8123-456789abcdef';
const second = '118f1d2a-3b4c-7def-8123-456789abcdef';

function rawRequestTarget(target: string): Promise<number> {
  return new Promise((resolve, reject) => {
    const request = rawHttpRequest(
      {
        host: '127.0.0.1',
        port: 34_131,
        method: 'GET',
        path: target,
        headers: { Host: '127.0.0.1:34131' },
      },
      (response) => {
        response.resume();
        response.on('end', () => resolve(response.statusCode ?? 0));
      },
    );
    request.on('error', reject);
    request.end();
  });
}

test('serves one no-store detail shell without changing either arbitrary address', async ({
  request,
}) => {
  const [left, right] = await Promise.all([
    request.get(`/archive/${first}`),
    request.get(`/archive/${second}`),
  ]);
  expect(left.status()).toBe(200);
  expect(right.status()).toBe(200);
  expect(await left.body()).toEqual(await right.body());
  expect(left.headers()['cache-control']).toBe('no-store');
  expect(left.headers()['referrer-policy']).toBe('no-referrer');
  expect(left.headers()['content-type']).toBe('text/html; charset=utf-8');
});

test('keeps archive list and rejects malformed detail targets before the app', async ({
  request,
}) => {
  expect((await request.get('/archive')).status()).toBe(200);
  expect((await request.get('/archive?code=discarded')).status()).toBe(200);
  for (const target of [
    '/archive/',
    `/archive/${first}/extra`,
    `/archive/${first}?x=1`,
    '/archive/%5C',
    '/archive/%00',
  ]) {
    const response = await request.get(target);
    expect(response.status()).toBe(404);
    expect((await response.body()).byteLength).toBe(0);
    expect(response.headers()['cache-control']).toBe('no-store');
    expect(response.headers()['referrer-policy']).toBe('no-referrer');
    expect(response.headers()['content-type']).toBeUndefined();
  }
  const malformed = await request.get('/archive/%');
  expect(malformed.status()).toBe(400);
  expect((await malformed.body()).byteLength).toBe(0);
  expect((await request.get('/archive/%2F')).status()).toBe(200);
});

test('forwards exact v1/v2 descendants before the static method guard', async ({ request }) => {
  const headers = {
    Cookie: 'route-proof=1',
    Origin: 'http://127.0.0.1:34131',
    'Sec-Fetch-Site': 'same-origin',
    'X-Csrf-Token': 'route-proof',
    Connection: 'X-Hop',
    'X-Hop': 'must-strip',
    'Content-Type': 'application/json',
    Referer: `http://127.0.0.1:34131/archive/${first}`,
  };
  const post = await request.post('/api/v1/example?x=1', {
    data: '{"proof":true}',
    headers,
  });
  expect(post.status()).toBe(207);
  expect(post.headers()['set-cookie']).toContain('__Host-pinpop_route_proof=kept');
  expect(post.headers()['x-response-hop']).toBeUndefined();
  expect(await post.json()).toEqual({
    method: 'POST',
    target: '/api/v1/example?x=1',
    body: '{"proof":true}',
    headers: {
      cookie: 'route-proof=1',
      origin: 'http://127.0.0.1:34131',
      fetchSite: 'same-origin',
      csrf: 'route-proof',
      contentType: 'application/json',
      referer: null,
      hop: null,
    },
  });
  const deleted = await request.delete('/api/v1/example');
  expect(deleted.status()).toBe(207);
  expect(await deleted.json()).toMatchObject({ method: 'DELETE', target: '/api/v1/example' });
  const detail = await request.get('/api/v2/saved-place-cards/proof?revision=1');
  expect(detail.status()).toBe(207);
  expect(await detail.json()).toMatchObject({
    method: 'GET',
    target: '/api/v2/saved-place-cards/proof?revision=1',
  });
  expect((await request.post('/api/v20/example')).status()).toBe(405);
});

test('applies Host and origin-form admission before static routing', async ({ request }) => {
  const wrongHost = await request.get('/', { headers: { Host: 'example.invalid' } });
  expect(wrongHost.status()).toBe(421);
  expect((await wrongHost.body()).byteLength).toBe(0);
  expect(await rawRequestTarget('http://127.0.0.1:34131/archive')).toBe(400);
});
