import { afterEach, describe, expect, it, vi } from 'vitest';
import { NativePetRequester, PET_REQUEST_BYTES, petRoute, type NativePetRequest } from './pet-request';

const TOKEN = 'pp_at_v1.' + 'A'.repeat(43);
const ID = '0f8fad5b-d9cb-469f-a165-70867728950e';
const ORIGIN = 'https://api.pinpop.example';
const signal = () => new AbortController().signal;
const json = (body: unknown, status = 200, headers: Record<string, string> = {}) => {
  const text = JSON.stringify(body);
  return new Response(text, { status, headers: { 'Content-Type': status >= 400 ? 'application/problem+json' : 'application/json',
    'Cache-Control': 'no-store', 'Content-Length': String(new TextEncoder().encode(text).byteLength), ...headers } });
};
const requester = (fetch: ReturnType<typeof vi.fn>) =>
  new NativePetRequester({ apiOrigin: ORIGIN, fetch: fetch as unknown as typeof globalThis.fetch });
const body = JSON.stringify({ requestId: ID, text: '성수 북카페' });
const QUOTA: NativePetRequest = { method: 'GET', path: '/api/v1/pet/quota' };
const ASK: NativePetRequest = { method: 'POST', path: '/api/v1/pet/interpretations', body };

afterEach(() => vi.useRealTimers());

describe('NativePetRequester (squirrel-pet-ai-questions R10)', () => {
  it('sends only the exact quota GET and interpretation POST with no-store, Bearer and JSON body', async () => {
    const fetch = vi.fn(async (_url: string, _init: RequestInit) => json({ ok: true }));
    const transport = requester(fetch);
    expect((await transport.request(TOKEN, QUOTA, signal())).kind).toBe('response');
    expect((await transport.request(TOKEN, ASK, signal())).kind).toBe('response');
    expect(fetch.mock.calls.map(call => [call[1]!.method, call[0]])).toEqual([
      ['GET', `${ORIGIN}/api/v1/pet/quota`],
      ['POST', `${ORIGIN}/api/v1/pet/interpretations`],
    ]);
    expect(fetch.mock.calls[0]![1]).toMatchObject({ cache: 'no-store', credentials: 'omit', redirect: 'error' });
    expect(fetch.mock.calls[0]![1]).not.toHaveProperty('body');
    expect(fetch.mock.calls[0]![1]!.headers).not.toHaveProperty('Content-Type');
    expect(fetch.mock.calls[1]![1]).toMatchObject({ cache: 'no-store', credentials: 'omit', redirect: 'error', body });
    expect(fetch.mock.calls[1]![1]!.headers).toMatchObject({ Authorization: `Bearer ${TOKEN}`, 'Content-Type': 'application/json' });
  });

  it('asks for pet-intent-v2 with exactly one header on the question only (pet-ai-recommend-handoff R3)', async () => {
    const fetch = vi.fn(async (_url: string, _init: RequestInit) => json({ ok: true }));
    const transport = requester(fetch);
    await transport.request(TOKEN, QUOTA, signal());
    await transport.request(TOKEN, ASK, signal());
    const [quotaHeaders, askHeaders] = fetch.mock.calls.map(call => call[1]!.headers as Record<string, string>);
    expect(Object.keys(quotaHeaders!).some(name => name.toLowerCase() === 'x-pinpop-pet-intent-version')).toBe(false);
    expect(Object.keys(askHeaders!).filter(name => name.toLowerCase() === 'x-pinpop-pet-intent-version')).toEqual(['X-PinPop-Pet-Intent-Version']);
    expect(askHeaders!['X-PinPop-Pet-Intent-Version']).toBe('pet-intent-v2');
    expect(fetch.mock.calls[1]![1]!.body).toBe(body);
  });

  it('never sends a route, method, query or body off the contract', async () => {
    const fetch = vi.fn(async () => json({ ok: true }));
    const transport = requester(fetch);
    const rejected = [
      { method: 'GET', path: '/api/v1/pet/quota?x=1' },
      { method: 'GET', path: '/api/v1/pet/interpretations' },
      { method: 'POST', path: '/api/v1/pet/quota', body },
      { method: 'GET', path: '/api/v1/pet/quota', body },
      { method: 'POST', path: '/api/v1/pet/interpretations' },
      { method: 'POST', path: '/api/v1/pet/interpretations/', body },
      { method: 'POST', path: '/api/v1/pet/interpretations', body: 'x'.repeat(PET_REQUEST_BYTES + 1) },
      { method: 'PUT', path: '/api/v1/pet/interpretations', body },
    ] as unknown as NativePetRequest[];
    for (const request of rejected) {
      expect(petRoute(request)).toBeNull();
      expect(await transport.request(TOKEN, request, signal())).toEqual({ kind: 'transport' });
    }
    expect(fetch).not.toHaveBeenCalled();
    expect(petRoute({ method: 'POST', path: '/api/v1/pet/interpretations', body: 'x'.repeat(PET_REQUEST_BYTES) })).not.toBeNull();
  });

  it('requires no-store and JSON, caps the response at 4 KiB and keeps pet problems for the feature', async () => {
    const reply = (response: Response) => requester(vi.fn(async () => response)).request(TOKEN, ASK, signal());
    expect(await reply(json({ ok: true }, 200, { 'Cache-Control': 'private' }))).toEqual({ kind: 'transport' });
    expect(await reply(new Response('{}', { status: 200, headers: { 'Content-Type': 'text/html', 'Cache-Control': 'no-store' } }))).toEqual({ kind: 'transport' });
    expect(await reply(new Response('{}', { status: 200, headers: { 'Content-Type': 'application/problem+json', 'Cache-Control': 'no-store' } }))).toEqual({ kind: 'transport' });
    expect(await reply(json({ pad: 'x'.repeat(4096) }))).toEqual({ kind: 'transport' });
    expect(await reply(json({ code: 'INSUFFICIENT_ACORNS', retryable: false, balance: 3, price: 10 }, 402))).toMatchObject({ kind: 'response', status: 402 });
    const limited = await reply(json({ code: 'PET_DAILY_LIMIT', retryable: false, resetsAt: '2026-11-21T15:00:00Z' }, 429, { 'Retry-After': '3600' }));
    expect(limited).toMatchObject({ kind: 'response', status: 429 });
    expect((limited as { retryNotBefore?: number }).retryNotBefore).toBeGreaterThan(Date.now());
    const auth = await reply(json({ type: 'https://pinpop.example/problems/auth', title: 'Authentication request failed', status: 401, code: 'AUTH_ACCESS_EXPIRED', retryable: true }, 401));
    expect(auth).toMatchObject({ kind: 'auth', problem: { code: 'AUTH_ACCESS_EXPIRED' } });
  });

  it('reports a bare 404 from a server without pet routes as a reply, not a transport failure', async () => {
    const bare = new Response('<html>Not Found</html>', { status: 404, headers: { 'Content-Type': 'text/html' } });
    expect(await requester(vi.fn(async () => bare)).request(TOKEN, QUOTA, signal())).toEqual({ kind: 'response', status: 404, bytes: new Uint8Array(0) });
  });

  it('gives up at 10 s for the quota and 15 s for the question without retrying', async () => {
    vi.useFakeTimers();
    const hang = () => vi.fn((_url: string, init: RequestInit) => new Promise<Response>((_, reject) =>
      init.signal?.addEventListener('abort', () => reject(new Error('aborted')))));
    const quotaFetch = hang();
    const quota = requester(quotaFetch).request(TOKEN, QUOTA, signal());
    await vi.advanceTimersByTimeAsync(10_000);
    expect(await quota).toEqual({ kind: 'transport' });
    const askFetch = hang();
    let settled = false;
    const ask = requester(askFetch).request(TOKEN, ASK, signal()).finally(() => { settled = true; });
    await vi.advanceTimersByTimeAsync(10_000);
    expect(settled).toBe(false);
    await vi.advanceTimersByTimeAsync(5_000);
    expect(await ask).toEqual({ kind: 'transport' });
    expect(quotaFetch).toHaveBeenCalledOnce();
    expect(askFetch).toHaveBeenCalledOnce();
  });

  it('stops at once when the caller aborts', async () => {
    const abort = new AbortController();
    const fetch = vi.fn((_url: string, init: RequestInit) => new Promise<Response>((_, reject) =>
      init.signal?.addEventListener('abort', () => reject(new Error('aborted')))));
    const pending = requester(fetch).request(TOKEN, ASK, abort.signal);
    abort.abort();
    expect(await pending).toEqual({ kind: 'transport' });
  });
});
