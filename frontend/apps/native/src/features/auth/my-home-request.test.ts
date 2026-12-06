import { afterEach, describe, expect, it, vi } from 'vitest';
import { MY_HOME_CATALOG_HEADER, NativeMyHomeRequester } from './my-home-request';
import { AuthenticatedNativeSavedPlaceVisitRecordRequester } from './saved-place-visit-record-request';
const TOKEN = 'pp_at_v1.' + 'A'.repeat(43);
const CARD = 'abcdef00-0000-4000-8000-000000000001';
const KEY = 'abcdef00-0000-4000-8000-000000000002';
const success = {
  schemaVersion: 'pinpop-saved-place-visit-record.v1',
  visit: {
    visitId: KEY,
    visitCount: 1,
    lastVisitedAt: '2026-10-03T01:00:00.000000Z',
    executionStatus: 'VISITED',
    completedPlanRevision: null,
  },
};
function response(body: unknown, status = 200, headers: Record<string, string> = {}) {
  const text = JSON.stringify(body);
  return new Response(text, {
    status,
    headers: {
      'Content-Type': 'application/json',
      'Content-Length': String(new TextEncoder().encode(text).byteLength),
      'Cache-Control': 'private, no-store, max-age=0',
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
      ...headers,
    },
  });
}
afterEach(() => {
  vi.useRealTimers();
});
describe('owner-fenced W5 Bearer transport', () => {
  it('writes the exact visit contract, absent If-Match and a single key without cookies or redirects', async () => {
    const fetch = vi.fn(async () => response(success));
    const requester = new AuthenticatedNativeSavedPlaceVisitRecordRequester({
      apiOrigin: 'https://api.pinpop.example',
      fetch,
    });
    await expect(
      requester.request(TOKEN, CARD, KEY, new AbortController().signal),
    ).resolves.toEqual({ kind: 'success', value: success });
    expect(fetch).toHaveBeenCalledOnce();
    const [url, init] = fetch.mock.calls[0]! as unknown as [string, RequestInit];
    expect(url).toBe(`https://api.pinpop.example/api/v1/saved-place-cards/${CARD}/visits`);
    expect(init).toMatchObject({
      method: 'POST',
      body: '{"completionMethod":"USER_CONFIRMED"}',
      cache: 'no-store',
      credentials: 'omit',
      redirect: 'error',
    });
    const headers = new Headers(init.headers);
    expect(headers.get('Idempotency-Key')).toBe(KEY);
    expect(headers.get('If-Match')).toBeNull();
    expect(headers.get('Authorization')).toBe(`Bearer ${TOKEN}`);
  });
  const invalidHeaders: Record<string, string>[] = [
    { ETag: '"unexpected"' },
    { 'Content-Length': '0001' },
    { Pragma: 'public' },
    { 'X-Content-Type-Options': 'unsafe' },
    { 'Cache-Control': 'public' },
    { 'Cache-Control': 'private, no-store' },
  ];
  it.each(invalidHeaders)('rejects invalid visit envelope %j', async (headers) => {
    const requester = new AuthenticatedNativeSavedPlaceVisitRecordRequester({
      apiOrigin: 'https://api.pinpop.example',
      fetch: async () => response(success, 200, headers),
    });
    expect((await requester.request(TOKEN, CARD, KEY, new AbortController().signal)).kind).toBe(
      'transport',
    );
  });
  it('has a 10-second deadline and never auto-retries a monetary mutation', async () => {
    vi.useFakeTimers();
    const fetch = vi.fn(() => new Promise<Response>(() => undefined));
    const requester = new NativeMyHomeRequester({ apiOrigin: 'https://api.pinpop.example', fetch });
    const writing = requester.request(
      TOKEN,
      { method: 'POST', path: '/attendance', body: JSON.stringify({ requestId: KEY }) },
      new AbortController().signal,
    );
    await vi.advanceTimersByTimeAsync(10_000);
    expect(await writing).toEqual({ kind: 'transport' });
    expect(fetch).toHaveBeenCalledOnce();
  });
  it('rejects owner injection at the closed transport route and oversized response bodies', async () => {
    const fetch = vi.fn(async () => response('x'.repeat(8192)));
    const requester = new NativeMyHomeRequester({ apiOrigin: 'https://api.pinpop.example', fetch });
    expect(
      (
        await requester.request(
          TOKEN,
          { method: 'GET', path: '/other-owner' } as never,
          new AbortController().signal,
        )
      ).kind,
    ).toBe('transport');
    expect(fetch).not.toHaveBeenCalled();
    expect(
      (await requester.request(TOKEN, { method: 'GET', path: '' }, new AbortController().signal))
        .kind,
    ).toBe('transport');
  });
});

it('sends the quest profile only on the exact home GET, preserving monetary requests', async () => {
  const fetch = vi.fn(async () => response({}));
  const requester = new NativeMyHomeRequester({ apiOrigin: 'https://api.pinpop.example', fetch });
  const controller = new AbortController();
  for (const request of [
    { method: 'GET', path: '' }, { method: 'GET', path: '/catalog' },
    { method: 'POST', path: '/attendance', body: JSON.stringify({ requestId: KEY }) },
    { method: 'POST', path: '/quest-claims', body: JSON.stringify({ requestId: KEY, questId: 'daily.save', periodKey: '2026-10-27', economyVersion: 'acorn-v1' }) },
  ] as const) await requester.request(TOKEN, request, controller.signal);
  const calls = fetch.mock.calls as unknown as [string, RequestInit][];
  expect(calls.map(([, init]) => new Headers(init.headers).get('X-PinPop-Quest-Policy')))
    .toEqual(['daily-weekly-current-v3', null, null, null]);
  expect(calls[2]![1].body).toBe(JSON.stringify({ requestId: KEY }));
});

it('binds every catalog home request, and only those, to exactly one my-home-v4 contract header', async () => {
  const fetch = vi.fn(async () => response({}, 200, { 'Cache-Control': 'no-store' }));
  const requester = new NativeMyHomeRequester({ apiOrigin: 'https://api.pinpop.example', fetch });
  const controller = new AbortController();
  const save = JSON.stringify({ requestId: KEY, catalogVersion: 'my-home-v4', expectedRevision: 0, selection: {} });
  for (const request of [
    { method: 'GET', path: '' }, { method: 'GET', path: '/catalog' },
    { method: 'PUT', path: '/customization', body: save },
    { method: 'POST', path: '/attendance', body: JSON.stringify({ requestId: KEY }) },
    { method: 'POST', path: '/purchases', body: JSON.stringify({ requestId: KEY }) },
    { method: 'POST', path: '/quest-claims', body: JSON.stringify({ requestId: KEY }) },
    { method: 'GET', path: '/playground' },
    { method: 'GET', path: '/playground/rankings?board=RICH_TOTAL' },
  ] as const) await requester.request(TOKEN, request, controller.signal);
  const calls = fetch.mock.calls as unknown as [string, RequestInit][];
  expect(calls).toHaveLength(8);
  expect(calls.map(([, init]) => new Headers(init.headers).get(MY_HOME_CATALOG_HEADER)))
    .toEqual([...Array(6).fill('my-home-v4'), null, null]);
  expect(MY_HOME_CATALOG_HEADER).toBe('X-PinPop-Home-Catalog');
  expect(calls[2]![1].body).toBe(save);
});

describe('playground Bearer routes', () => {
  const requester = (fetch: ReturnType<typeof vi.fn>) =>
    new NativeMyHomeRequester({ apiOrigin: 'https://api.pinpop.example', fetch: fetch as unknown as typeof globalThis.fetch });
  const noContent = () => new Response(null, { status: 204, headers: { 'Cache-Control': 'no-store' } });
  const signal = () => new AbortController().signal;
  const KEY_BODY = JSON.stringify({ requestId: KEY });

  it('sends only the exact playground routes with their method and body rules', async () => {
    const fetch = vi.fn(async () => response({ ok: true }, 200, { 'Cache-Control': 'no-store' }));
    const transport = requester(fetch);
    const accepted = [
      { method: 'GET', path: '/playground' },
      { method: 'POST', path: '/playground/scratch-tickets/open', body: KEY_BODY },
      { method: 'POST', path: '/playground/acorn-ten/plays', body: KEY_BODY },
      { method: 'POST', path: `/playground/acorn-ten/plays/${CARD}/finish`, body: KEY_BODY },
      { method: 'POST', path: '/playground/odd-even/rounds', body: KEY_BODY },
      { method: 'POST', path: `/playground/odd-even/chains/${CARD}/collect`, body: KEY_BODY },
      { method: 'GET', path: '/playground/rankings?board=RICH_TOTAL' },
      { method: 'PUT', path: '/playground/settings', body: '{"rankingVisible":false}' },
    ] as const;
    for (const request of accepted) expect((await transport.request(TOKEN, request, signal())).kind).toBe('response');
    expect(fetch.mock.calls.map((call) => (call as unknown as [string, RequestInit])[1].method)).toEqual(
      accepted.map((request) => request.method),
    );
    expect((fetch.mock.calls[6] as unknown as [string])[0]).toBe(
      'https://api.pinpop.example/api/v1/me/home/playground/rankings?board=RICH_TOTAL',
    );
    fetch.mockClear();
    const rejected = [
      { method: 'POST', path: '/playground' },
      { method: 'GET', path: '/playground', body: '{}' },
      { method: 'POST', path: '/playground/scratch-tickets/open' },
      { method: 'POST', path: '/playground/scratch-tickets/not-a-uuid/reveal' },
      { method: 'GET', path: '/playground/rankings?board=OTHER' },
      { method: 'GET', path: '/playground/rankings?board=LEAGUE&owner=x' },
      { method: 'POST', path: '/playground/odd-even/rounds', body: 'x'.repeat(8193) },
      { method: 'POST', path: `/playground/acorn-ten/plays/${CARD}/finish`, body: 'x'.repeat(32_769) },
      { method: 'POST', path: '/playground/../me', body: KEY_BODY },
    ] as const;
    for (const request of rejected) expect((await transport.request(TOKEN, request, signal())).kind).toBe('transport');
    expect(fetch).not.toHaveBeenCalled();
    const finish = { method: 'POST', path: `/playground/acorn-ten/plays/${CARD}/finish`, body: 'x'.repeat(32_768) } as const;
    expect((await transport.request(TOKEN, finish, signal())).kind).toBe('response');
  });

  it('accepts a bodiless 204 only for reveal and celebration ack', async () => {
    const fetch = vi.fn(async () => noContent());
    const transport = requester(fetch);
    for (const path of [`/playground/scratch-tickets/${CARD}/reveal`, '/playground/league/celebrations/2026-11-16/ack'] as const)
      expect(await transport.request(TOKEN, { method: 'POST', path }, signal())).toEqual({
        kind: 'response',
        status: 204,
        bytes: new Uint8Array(0),
      });
    const open = { method: 'POST', path: '/playground/scratch-tickets/open', body: KEY_BODY } as const;
    expect(await transport.request(TOKEN, open, signal())).toEqual({ kind: 'transport' });
    fetch.mockImplementation(async () => new Response(null, { status: 204 }));
    const reveal = { method: 'POST', path: `/playground/scratch-tickets/${CARD}/reveal` } as const;
    expect(await transport.request(TOKEN, reveal, signal())).toEqual({ kind: 'transport' });
  });

  it('allows a 32 KiB ranking response but caps the state read lower', async () => {
    const fetch = vi.fn(async () => response('x'.repeat(20_000), 200, { 'Cache-Control': 'no-store' }));
    const transport = requester(fetch);
    const ranking = { method: 'GET', path: '/playground/rankings?board=LEAGUE' } as const;
    expect((await transport.request(TOKEN, ranking, signal())).kind).toBe('response');
    expect((await transport.request(TOKEN, { method: 'GET', path: '/playground' }, signal())).kind).toBe('transport');
  });
});
