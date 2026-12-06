import { afterEach, describe, expect, it, vi } from 'vitest';
import { NativeCommunityRequester, type NativeCommunityRequest } from './community-request';

const TOKEN = 'pp_at_v1.' + 'A'.repeat(43);
const ID = '0f8fad5b-d9cb-469f-a165-70867728950e';
const CURSOR = `1763514123123456.${ID}`;
const ORIGIN = 'https://api.pinpop.example';
const signal = () => new AbortController().signal;
const json = (body: unknown, status = 200, headers: Record<string, string> = {}) => {
  const text = JSON.stringify(body);
  return new Response(text, { status, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store',
    'Content-Length': String(new TextEncoder().encode(text).byteLength), ...headers } });
};
const noContent = () => new Response(null, { status: 204, headers: { 'Cache-Control': 'no-store' } });
const webp = (bytes = 64) => {
  const body = new Uint8Array(bytes);
  body.set([...'RIFF'].map(c => c.charCodeAt(0)), 0);
  body.set([...'WEBP'].map(c => c.charCodeAt(0)), 8);
  return new Response(body, { status: 200, headers: { 'Content-Type': 'image/webp', 'Cache-Control': 'private, no-store', 'Content-Length': String(bytes) } });
};
const requester = (fetch: ReturnType<typeof vi.fn>) =>
  new NativeCommunityRequester({ apiOrigin: ORIGIN, fetch: fetch as unknown as typeof globalThis.fetch });
const body = JSON.stringify({ requestId: ID });

afterEach(() => vi.useRealTimers());

describe('community Bearer routes (R26)', () => {
  it('sends exactly the allowlisted routes with their method, query and body rules', async () => {
    const fetch = vi.fn(async (_url: string, _init: RequestInit) => json({ ok: true }));
    const transport = requester(fetch);
    const accepted: NativeCommunityRequest[] = [
      { method: 'GET', path: '/posts' },
      { method: 'GET', path: '/posts?topic=CAFE' },
      { method: 'GET', path: `/posts?topic=FOOD&cursor=${CURSOR}` },
      { method: 'GET', path: `/posts?cursor=${CURSOR}` },
      { method: 'GET', path: '/best' },
      { method: 'POST', path: '/posts', body },
      { method: 'GET', path: `/posts/${ID}` },
      { method: 'PUT', path: `/posts/${ID}`, body },
      { method: 'GET', path: `/attachable-places?cardId=${ID}` },
      { method: 'GET', path: `/attachable-places?cursor=${CURSOR}` },
      { method: 'POST', path: `/posts/${ID}/places/4/save`, body },
      { method: 'PUT', path: `/posts/${ID}/reactions/LIKE` },
      { method: 'DELETE', path: `/posts/${ID}/reactions/WANT_TO_GO` },
      { method: 'GET', path: `/posts/${ID}/comments?cursor=${CURSOR}` },
      { method: 'POST', path: `/posts/${ID}/comments`, body },
      { method: 'PUT', path: `/comments/${ID}`, body },
      { method: 'POST', path: '/blocks', body },
      { method: 'GET', path: '/blocks' },
    ];
    for (const request of accepted) expect((await transport.request(TOKEN, request, signal())).kind).toBe('response');
    expect(fetch.mock.calls.map(call => [call[1]!.method, call[0]])).toEqual(accepted.map(r => [r.method, `${ORIGIN}/api/v1/community${r.path}`]));
    const init = fetch.mock.calls[5]![1]!;
    expect(init).toMatchObject({ cache: 'no-store', credentials: 'omit', redirect: 'error', body });
    expect(init.headers).toMatchObject({ Authorization: `Bearer ${TOKEN}`, 'Content-Type': 'application/json' });
  });

  it('never sends anything off the allowlist', async () => {
    const fetch = vi.fn(async () => json({ ok: true }));
    const transport = requester(fetch);
    const rejected: NativeCommunityRequest[] = [
      { method: 'GET', path: '/posts?topic=SHOP' },
      { method: 'GET', path: `/posts?cursor=${CURSOR}&topic=FOOD` },
      { method: 'GET', path: '/posts?owner=x' },
      { method: 'GET', path: '/posts/not-a-uuid' },
      { method: 'POST', path: '/posts' },
      { method: 'GET', path: '/best', body },
      { method: 'POST', path: `/posts/${ID}/places/5/save`, body },
      { method: 'PUT', path: `/posts/${ID}/reactions/LOVE` },
      { method: 'GET', path: `/attachable-places?cardId=${ID}&cursor=${CURSOR}` },
      { method: 'POST', path: '/posts', body: 'x'.repeat(8193) },
      { method: 'GET', path: '/posts/../me' },
      { method: 'GET', path: '/ops/community/reports' },
    ];
    for (const request of rejected) expect(await transport.request(TOKEN, request, signal())).toEqual({ kind: 'transport' });
    expect(fetch).not.toHaveBeenCalled();
    expect((await transport.request(TOKEN, { method: 'POST', path: '/posts', body: 'x'.repeat(8192) }, signal())).kind).toBe('response');
  });

  it('accepts a bodiless 204 only on delete, report and unblock', async () => {
    const fetch = vi.fn(async () => noContent());
    const transport = requester(fetch);
    for (const request of [{ method: 'DELETE', path: `/posts/${ID}` }, { method: 'DELETE', path: `/comments/${ID}` },
      { method: 'POST', path: '/reports', body }, { method: 'DELETE', path: `/blocks/${ID}` }] as NativeCommunityRequest[])
      expect(await transport.request(TOKEN, request, signal())).toMatchObject({ kind: 'response', status: 204 });
    for (const request of [{ method: 'DELETE', path: `/posts/${ID}/reactions/LIKE` }, { method: 'POST', path: '/posts', body },
      { method: 'GET', path: '/best' }] as NativeCommunityRequest[])
      expect(await transport.request(TOKEN, request, signal())).toEqual({ kind: 'transport' });
    const missingNoStore = vi.fn(async () => new Response(null, { status: 204 }));
    expect(await requester(missingNoStore).request(TOKEN, { method: 'DELETE', path: `/posts/${ID}` }, signal())).toEqual({ kind: 'transport' });
  });

  it('caps responses per route and reads closed-gate problems for the feature', async () => {
    const big = { items: 'x'.repeat(40_000) };
    const transport = requester(vi.fn(async () => json(big)));
    expect((await transport.request(TOKEN, { method: 'GET', path: '/posts' }, signal())).kind).toBe('response');
    expect(await transport.request(TOKEN, { method: 'GET', path: `/posts/${ID}` }, signal())).toEqual({ kind: 'transport' });
    const closed = await requester(vi.fn(async () => json({ code: 'COMMUNITY_UNAVAILABLE', retryable: true }, 503)))
      .request(TOKEN, { method: 'GET', path: '/best' }, signal());
    expect(closed).toMatchObject({ kind: 'response', status: 503 });
    const limited = await requester(vi.fn(async () => json({ code: 'RATE_LIMITED', retryable: true }, 429, { 'Retry-After': '30' })))
      .request(TOKEN, { method: 'POST', path: '/posts', body }, signal());
    expect(limited).toMatchObject({ kind: 'response', status: 429, retryNotBefore: expect.any(Number) });
  });

  it('reads an older edge or server without community routes as unsupported, and access problems as auth', async () => {
    const html = new Response('<html>Not Found</html>', { status: 404, headers: { 'Content-Type': 'text/html' } });
    expect(await requester(vi.fn(async () => html)).request(TOKEN, { method: 'GET', path: '/best' }, signal())).toEqual({ kind: 'unsupported' });
    const problem = { type: 'https://pinpop.example/problems/auth', title: 'Authentication request failed', status: 401, code: 'AUTH_ACCESS_MISSING', retryable: true };
    const denied = await requester(vi.fn(async () => json(problem, 401, { 'Content-Type': 'application/problem+json' })))
      .request(TOKEN, { method: 'GET', path: '/best' }, signal());
    expect(denied).toMatchObject({ kind: 'auth', problem: { code: 'AUTH_ACCESS_MISSING' } });
  });

  it('turns a WebP place photo into a memory-only data URI within 1 MiB', async () => {
    const path = `/posts/${ID}/places/0/image` as const;
    const image = await requester(vi.fn(async () => webp())).request(TOKEN, { method: 'GET', path }, signal());
    expect(image).toMatchObject({ kind: 'image', dataUri: expect.stringMatching(/^data:image\/webp;base64,/) });
    expect(await requester(vi.fn(async () => webp(1024 * 1024 + 1))).request(TOKEN, { method: 'GET', path }, signal())).toEqual({ kind: 'transport' });
    const notWebp = new Response(new Uint8Array(64), { status: 200, headers: { 'Content-Type': 'image/webp', 'Cache-Control': 'no-store' } });
    expect(await requester(vi.fn(async () => notWebp)).request(TOKEN, { method: 'GET', path }, signal())).toEqual({ kind: 'transport' });
    const missing = await requester(vi.fn(async () => json({ code: 'PLACE_NOT_FOUND', retryable: false }, 404))).request(TOKEN, { method: 'GET', path }, signal());
    expect(missing).toMatchObject({ kind: 'response', status: 404 });
  });

  it('gives up at the 10 s deadline without retrying a write', async () => {
    vi.useFakeTimers();
    const fetch = vi.fn((_url: string, init: RequestInit) => new Promise<Response>((_, reject) =>
      init.signal?.addEventListener('abort', () => reject(new Error('aborted')))));
    const pending = requester(fetch).request(TOKEN, { method: 'DELETE', path: `/posts/${ID}` }, signal());
    await vi.advanceTimersByTimeAsync(10_000);
    expect(await pending).toEqual({ kind: 'transport' });
    expect(fetch).toHaveBeenCalledOnce();
  });
});
