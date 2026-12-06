import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  canonicalSupportMutationPayload,
  createSupportIdempotencyKey,
  encodeCommunicationCursor,
} from '@pinpop/shared/support';
import { AuthApiFailure, readCsrfCookie } from './auth-api';
import { WebCommunicationAuthority } from './communication-authority';
import { WebCommunicationTransport } from './communication-request';
import type {
  CommunicationOwner,
  PrivateCommunicationRequest,
  WebCommunicationRequest,
} from './communication-contract';

const ORIGIN = 'https://web.pinpop.test';
const NOW = Date.UTC(2026, 9, 22, 12);
const ID = '11111111-1111-4111-8111-111111111111';
const OTHER = '22222222-2222-4222-8222-222222222222';
const CSRF_A = 'A'.repeat(43),
  CSRF_B = 'B'.repeat(42) + 'A';
const KEY = createSupportIdempotencyKey(NOW, ID);
const ACCOUNT = {
  schemaVersion: '1',
  state: 'authenticated',
  provider: 'kakao',
  policyAcceptanceRequired: false,
} as const;
const RECEIPT = {
  schemaVersion: 1,
  ticketId: ID,
  ticketNumber: 'SUP-AAAAAAAAAAAA',
  receivedAt: new Date(NOW).toISOString(),
  expiresAt: new Date(NOW + 90 * 86_400_000).toISOString(),
};
const BODY = canonicalSupportMutationPayload('CREATE_TICKET', {
  schemaVersion: 1,
  category: 'BUG',
  title: '합성 제목',
  body: '합성 본문',
  diagnostics: null,
});
function authProblem() {
  return {
    type: 'https://pinpop.example/problems/auth' as const,
    title: 'Authentication request failed' as const,
    status: 401 as const,
    code: 'AUTH_ACCESS_EXPIRED' as const,
    retryable: true,
  };
}
function response(
  path: string,
  body: unknown,
  status = 200,
  headers: Record<string, string> = {},
  raw?: Uint8Array | string,
) {
  const content = raw ?? JSON.stringify(body);
  const bytes =
    typeof content === 'string' ? new TextEncoder().encode(content) : new Uint8Array(content);
  const result = new Response(bytes.buffer, {
    status,
    headers: {
      'Content-Type': 'application/json',
      'Cache-Control': 'no-store',
      'Referrer-Policy': 'no-referrer',
      'Content-Length': String(bytes.length),
      ...headers,
    },
  });
  Object.defineProperty(result, 'url', { value: ORIGIN + path });
  return result;
}
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}
function fixture(fetcher?: (path: string, init?: RequestInit) => Promise<Response>) {
  const state = {
    epoch: 1 as number | null,
    generation: 1,
    allowed: true,
    cookie: '__Host-pinpop_csrf=' + CSRF_A,
  };
  const me = vi.fn(async () => ACCOUNT);
  const refresh = vi.fn(async () => ACCOUNT);
  const rebind = vi.fn(async () => {
    state.cookie = '__Host-pinpop_csrf=' + CSRF_A;
  });
  const publish = vi.fn(),
    project = vi.fn();
  const fetch = vi.fn<typeof globalThis.fetch>(async (input, init) =>
    fetcher ? fetcher(String(input), init) : response(String(input), RECEIPT, 201),
  );
  const authority = new WebCommunicationAuthority({
    epoch: () => state.epoch,
    generation: () => state.generation,
    allowed: () => state.allowed,
    csrf: () => readCsrfCookie(state.cookie),
    me,
    refresh,
    rebind,
    publish,
    project,
    fetch,
    origin: () => ORIGIN,
    now: () => NOW,
    randomUuid: () => ID,
  });
  return { state, authority, me, refresh, rebind, publish, project, fetch };
}
afterEach(() => vi.useRealTimers());

describe('communication owner admission and continuity', () => {
  it('coalesces fresh verification, pins CSRF before draft admission and exposes only an opaque owner', async () => {
    const f = fixture(),
      waiting = deferred<typeof ACCOUNT>();
    f.me.mockImplementationOnce(() => waiting.promise);
    const a = f.authority.prepare(),
      b = f.authority.prepare();
    expect(a).toBe(b);
    expect(f.authority.currentOwner()).toBeNull();
    waiting.resolve(ACCOUNT);
    const owner = await a;
    expect(owner).not.toBeNull();
    expect(Object.keys(owner!)).toEqual([]);
    expect(f.me).toHaveBeenCalledTimes(1);
    expect(await f.authority.prepare()).toBe(owner);
    expect(f.me).toHaveBeenCalledTimes(1);
  });
  it('does one initial rebind before fresh /me when CSRF is missing', async () => {
    const f = fixture();
    f.state.cookie = '';
    expect(await f.authority.prepare()).not.toBeNull();
    expect(f.rebind).toHaveBeenCalledTimes(1);
    expect(f.me).toHaveBeenCalledTimes(1);
  });
  it.each(['malformed', 'duplicate'])(
    'does not admit draft with continually %s CSRF',
    async (kind) => {
      const f = fixture();
      f.state.cookie =
        kind === 'duplicate'
          ? '__Host-pinpop_csrf=' + CSRF_A + '; __Host-pinpop_csrf=' + CSRF_B
          : '__Host-pinpop_csrf=invalid';
      f.rebind.mockImplementationOnce(async () => undefined);
      expect(await f.authority.prepare()).toBeNull();
      expect(f.rebind).toHaveBeenCalledTimes(1);
      expect(f.me).not.toHaveBeenCalled();
    },
  );
  it('rejects a moving CSRF bracket without projecting stale account state', async () => {
    const f = fixture(),
      waiting = deferred<typeof ACCOUNT>();
    f.me.mockImplementationOnce(() => waiting.promise);
    const pending = f.authority.prepare();
    f.state.cookie = '__Host-pinpop_csrf=' + CSRF_B;
    waiting.resolve(ACCOUNT);
    expect(await pending).toBeNull();
    expect(f.publish).not.toHaveBeenCalled();
    expect(f.project).not.toHaveBeenCalled();
  });
  it('bounds preparation to eight seconds and does not publish a later /me', async () => {
    vi.useFakeTimers();
    const f = fixture(),
      waiting = deferred<typeof ACCOUNT>();
    f.me.mockImplementationOnce(() => waiting.promise);
    const pending = f.authority.prepare();
    await vi.advanceTimersByTimeAsync(8_000);
    expect(await pending).toBeNull();
    waiting.resolve(ACCOUNT);
    await Promise.resolve();
    await Promise.resolve();
    expect(f.authority.currentOwner()).toBeNull();
    expect(f.publish).not.toHaveBeenCalled();
  });
  it('preserves the same owner through temporary Auth work and generation advances', async () => {
    const f = fixture(),
      cleanup = vi.fn();
    f.authority.registerCleanup({}, cleanup);
    const owner = (await f.authority.prepare())!;
    f.state.allowed = false;
    f.state.generation++;
    expect(f.authority.currentOwner()).toBe(owner);
    expect(f.authority.checkOwner(owner)).toBe(true);
    expect(cleanup).not.toHaveBeenCalled();
    f.state.allowed = true;
    expect(await f.authority.prepare()).toBe(owner);
    expect(cleanup).not.toHaveBeenCalled();
  });
  it('keeps getters pure and cleans every successor owner, including a second principal end', async () => {
    const f = fixture(),
      cleanup = vi.fn();
    f.authority.registerCleanup({}, cleanup);
    const a = (await f.authority.prepare())!;
    f.state.cookie = '__Host-pinpop_csrf=' + CSRF_B;
    expect(f.authority.currentOwner()).toBeNull();
    expect(f.authority.currentOwner()).toBeNull();
    expect(cleanup).not.toHaveBeenCalled();
    expect(f.authority.checkOwner(a)).toBe(false);
    expect(cleanup).toHaveBeenCalledTimes(1);
    const b = await f.authority.prepare();
    expect(b).not.toBe(a);
    f.state.epoch = null;
    f.authority.invalidate();
    expect(cleanup).toHaveBeenCalledTimes(2);
    f.state.epoch = 3;
    const c = await f.authority.prepare();
    expect(c).not.toBe(b);
    f.state.epoch = null;
    f.authority.invalidate();
    expect(cleanup).toHaveBeenCalledTimes(3);
  });
  it('rechecks fresh /me after one initial confirmed 401 recovery', async () => {
    const f = fixture();
    f.me.mockRejectedValueOnce(new AuthApiFailure('problem', authProblem()));
    expect(await f.authority.prepare()).not.toBeNull();
    expect(f.refresh).toHaveBeenCalledTimes(1);
    expect(f.me).toHaveBeenCalledTimes(2);
  });
});

describe('pinned private communication transport', () => {
  it('repeats a confirmed 401 once with the exact original body/key/CSRF', async () => {
    let calls = 0;
    const f = fixture(async (path) =>
      ++calls === 1
        ? response(path, authProblem(), 401, { 'Content-Type': 'application/problem+json' })
        : response(path, RECEIPT, 201),
    );
    const owner = (await f.authority.prepare())!;
    const result = await f.authority.request(
      { kind: 'create-ticket', body: BODY, key: KEY },
      new AbortController().signal,
      owner,
    );
    expect(result.kind).toBe('response');
    expect(f.refresh).toHaveBeenCalledTimes(1);
    expect(f.fetch).toHaveBeenCalledTimes(2);
    for (const [, init] of f.fetch.mock.calls) {
      expect(init?.body).toBe(BODY);
      expect(new Headers(init?.headers).get('Idempotency-Key')).toBe(KEY);
      expect(new Headers(init?.headers).get('X-PinPop-CSRF')).toBe(CSRF_A);
      expect(new Headers(init?.headers).has('Authorization')).toBe(false);
      expect(init?.credentials).toBe('same-origin');
      expect(init?.referrerPolicy).toBe('no-referrer');
      expect(init?.redirect).toBe('error');
    }
  });
  it('does not run a second automatic recovery', async () => {
    const f = fixture(async (path) =>
      response(path, authProblem(), 401, { 'Content-Type': 'application/problem+json' }),
    );
    const owner = (await f.authority.prepare())!;
    expect(
      (
        await f.authority.request(
          { kind: 'create-ticket', body: BODY, key: KEY },
          new AbortController().signal,
          owner,
        )
      ).kind,
    ).toBe('auth');
    expect(f.fetch).toHaveBeenCalledTimes(2);
    expect(f.refresh).toHaveBeenCalledTimes(1);
  });
  it('pins A at dispatch even when cookies switch to B inside fetch, then discards late201', async () => {
    const f = fixture(async (path, init) => {
      expect(new Headers(init?.headers).get('X-PinPop-CSRF')).toBe(CSRF_A);
      f.state.cookie = '__Host-pinpop_csrf=' + CSRF_B;
      return response(path, RECEIPT, 201);
    });
    const cleanup = vi.fn();
    f.authority.registerCleanup({}, cleanup);
    const owner = (await f.authority.prepare())!;
    const result = await f.authority.request(
      { kind: 'create-ticket', body: BODY, key: KEY },
      new AbortController().signal,
      owner,
    );
    expect(result.kind).toBe('transport');
    expect(cleanup).toHaveBeenCalledTimes(1);
    expect(f.fetch).toHaveBeenCalledTimes(1);
  });
  it('does not retarget frozen data after a recovery rebind changes CSRF', async () => {
    const f = fixture(async (path) =>
      response(path, authProblem(), 401, { 'Content-Type': 'application/problem+json' }),
    );
    f.refresh.mockImplementationOnce(async () => {
      f.state.cookie = '__Host-pinpop_csrf=' + CSRF_B;
      return ACCOUNT;
    });
    const owner = (await f.authority.prepare())!;
    const result = await f.authority.request(
      { kind: 'create-ticket', body: BODY, key: KEY },
      new AbortController().signal,
      owner,
    );
    expect(result.kind).toBe('transport');
    expect(f.fetch).toHaveBeenCalledTimes(1);
    expect(f.authority.currentOwner()).toBeNull();
    expect(f.project).not.toHaveBeenCalled();
  });
  it('does not publish late recovery Auth state after timeout', async () => {
    vi.useFakeTimers();
    const f = fixture(async (path) =>
      response(path, authProblem(), 401, { 'Content-Type': 'application/problem+json' }),
    );
    const owner = (await f.authority.prepare())!,
      waiting = deferred<typeof ACCOUNT>();
    f.refresh.mockImplementationOnce(() => waiting.promise);
    const published = f.publish.mock.calls.length;
    const pending = f.authority.request(
      { kind: 'create-ticket', body: BODY, key: KEY },
      new AbortController().signal,
      owner,
    );
    await vi.advanceTimersByTimeAsync(8_000);
    expect(await pending).toMatchObject({ kind: 'transport', reason: 'timeout' });
    waiting.resolve(ACCOUNT);
    await Promise.resolve();
    await Promise.resolve();
    expect(f.publish).toHaveBeenCalledTimes(published);
    expect(f.project).not.toHaveBeenCalled();
    expect(f.fetch).toHaveBeenCalledTimes(1);
  });
  it('treats feature403 as capability denial without Auth projection', async () => {
    const f = fixture(async (path) =>
      response(path, { schemaVersion: 1, code: 'OPERATOR_FORBIDDEN', field: null }, 403),
    );
    const owner = (await f.authority.prepare())!;
    expect(
      await f.authority.request(
        { kind: 'operator-tickets', query: [] },
        new AbortController().signal,
        owner,
      ),
    ).toMatchObject({ kind: 'response', status: 403 });
    expect(f.project).not.toHaveBeenCalled();
    expect(f.refresh).not.toHaveBeenCalled();
  });
  it('rejects a late private read after observed cookie replacement (GET has no server CSRF fence)', async () => {
    const waiting = deferred<Response>();
    const f = fixture(() => waiting.promise);
    const owner = (await f.authority.prepare())!;
    const pending = f.authority.request(
      { kind: 'tickets', query: [] },
      new AbortController().signal,
      owner,
    );
    f.state.cookie = '__Host-pinpop_csrf=' + CSRF_B;
    waiting.resolve(
      response('/api/v1/support/tickets', { schemaVersion: 1, items: [], nextCursor: null }),
    );
    expect((await pending).kind).toBe('transport');
    expect(f.refresh).not.toHaveBeenCalled();
  });
});

describe('closed communication wire and anonymous public reads', () => {
  function publicFixture(make: (path: string) => Response) {
    const binding = vi.fn(() => {
      throw new Error('Private authority must stay dormant');
    });
    const recover = vi.fn(async () => false),
      projectAuth = vi.fn();
    const fetch = vi.fn<typeof globalThis.fetch>(async (input) => make(String(input)));
    return {
      fetch,
      binding,
      recover,
      projectAuth,
      transport: new WebCommunicationTransport({
        fetch,
        origin: () => ORIGIN,
        binding,
        recover,
        projectAuth,
      }),
    };
  }
  it('omits credentials and never touches private binding/recovery on public cold reads', async () => {
    const f = publicFixture((path) =>
      response(path, { schemaVersion: 1, items: [], nextCursor: null }),
    );
    expect(
      await f.transport.request({ kind: 'announcements', query: [] }, new AbortController().signal),
    ).toMatchObject({ kind: 'response', status: 200 });
    expect(f.fetch.mock.calls[0]?.[1]).toMatchObject({
      credentials: 'omit',
      mode: 'same-origin',
      cache: 'no-store',
      redirect: 'error',
      referrerPolicy: 'no-referrer',
    });
    expect(f.binding).not.toHaveBeenCalled();
    expect(f.recover).not.toHaveBeenCalled();
  });
  it.each([
    ['duplicate JSON', '{"schemaVersion":1,"schemaVersion":1,"items":[],"nextCursor":null}'],
    ['unknown field', '{"schemaVersion":1,"items":[],"nextCursor":null,"debug":"denied"}'],
    ['invalid UTF8', new Uint8Array([0xff])],
    ['oversized body', ' '.repeat(256 * 1024 + 1)],
  ])('rejects %s without publishing an empty success', async (_name, raw) => {
    const f = publicFixture((path) => response(path, null, 200, {}, raw as string | Uint8Array));
    expect(
      (
        await f.transport.request(
          { kind: 'announcements', query: [] },
          new AbortController().signal,
        )
      ).kind,
    ).toBe('transport');
  });
  it.each<Record<string, string>>([
    { 'Content-Type': 'text/html' },
    { 'Cache-Control': 'public' },
    { 'Referrer-Policy': 'origin' },
    { 'Content-Length': '999999999' },
  ])('rejects wrong MIME/cache/privacy/length headers %j', async (headers) => {
    const f = publicFixture((path) =>
      response(path, { schemaVersion: 1, items: [], nextCursor: null }, 200, headers),
    );
    expect(
      (
        await f.transport.request(
          { kind: 'announcements', query: [] },
          new AbortController().signal,
        )
      ).kind,
    ).toBe('transport');
  });
  it('rejects unknown request fields, duplicate filters and arbitrary paths before dispatch', async () => {
    const f = publicFixture((path) => response(path, null));
    for (const request of [
      { kind: 'announcements', query: [], path: 'https://elsewhere.test' },
      {
        kind: 'announcements',
        query: [
          ['pageSize', '20'],
          ['pageSize', '20'],
        ],
      },
      { kind: 'announcement', id: '../private' },
      { kind: 'delete-ticket', id: ID },
    ])
      expect(
        (
          await f.transport.request(
            request as WebCommunicationRequest,
            new AbortController().signal,
          )
        ).kind,
      ).toBe('transport');
    expect(f.fetch).not.toHaveBeenCalled();
  });
  it('binds next cursor kind/filter/anchor and requested page size', async () => {
    const notice = {
      id: ID,
      category: 'GENERAL',
      title: '공지',
      pinned: false,
      publishedAt: new Date(NOW).toISOString(),
      updatedAt: new Date(NOW).toISOString(),
    };
    const wrong = encodeCommunicationCursor({
      v: 1,
      kind: 'announcements',
      filters: {},
      anchor: { id: OTHER, pinned: false, publishedAt: notice.publishedAt },
    });
    const f = publicFixture((path) =>
      response(path, { schemaVersion: 1, items: [notice], nextCursor: wrong }),
    );
    expect(
      (
        await f.transport.request(
          { kind: 'announcements', query: [] },
          new AbortController().signal,
        )
      ).kind,
    ).toBe('transport');
  });
  it('rejects target-mismatched receipts and noncanonical payloads', async () => {
    const owner = {} as CommunicationOwner;
    const fetch = vi.fn<typeof globalThis.fetch>(async (input) =>
      response(String(input), {
        schemaVersion: 1,
        ticketId: OTHER,
        reviewedAt: new Date(NOW).toISOString(),
      }),
    );
    const transport = new WebCommunicationTransport({
      fetch,
      origin: () => ORIGIN,
      binding: () => ({ csrf: CSRF_A }),
      recover: async () => false,
      projectAuth: () => undefined,
    });
    expect(
      (
        await transport.request(
          { kind: 'acknowledge', id: ID, key: KEY, body: '{"schemaVersion":1}' },
          new AbortController().signal,
          owner,
        )
      ).kind,
    ).toBe('transport');
    fetch.mockClear();
    expect(
      (
        await transport.request(
          { kind: 'create-ticket', body: BODY + ' ', key: KEY } as PrivateCommunicationRequest,
          new AbortController().signal,
          owner,
        )
      ).kind,
    ).toBe('transport');
    expect(fetch).not.toHaveBeenCalled();
  });
});

describe('operator photo-repair transport', () => {
  const photoPath = '/api/v1/ops/place-photo-repairs';
  const place = '11111111-1111-5111-8111-111111111111';
  const body = JSON.stringify({ selections: [{ publicPlaceId: place, selectionVersion: 'a'.repeat(64) }] });

  it('pins the private method, path, browser carrier, body and key across auth recovery', async () => {
    const owner = {} as CommunicationOwner;
    const recover = vi.fn(async () => true);
    const fetch = vi.fn<typeof globalThis.fetch>(async (input, init) => {
      if (init?.method === 'GET') return response(String(input), { items: [], nextCursor: null });
      if (fetch.mock.calls.length === 2)
        return response(String(input), authProblem(), 401, { 'Content-Type': 'application/problem+json' });
      return response(String(input), { items: [] });
    });
    const transport = new WebCommunicationTransport({
      fetch, origin: () => ORIGIN, binding: (target) => target === owner ? { csrf: CSRF_A } : null,
      recover, projectAuth: () => undefined,
    });
    const signal = new AbortController().signal;
    expect((await transport.request({ kind: 'operator-photo-repairs', cursor: place }, signal, owner)).kind)
      .toBe('response');
    expect((await transport.request({ kind: 'operator-photo-repair-submit', key: KEY, body }, signal, owner)).kind)
      .toBe('response');
    expect(fetch.mock.calls.map(([path]) => path)).toEqual([`${photoPath}?cursor=${place}`, photoPath, photoPath]);
    expect(fetch.mock.calls[0]?.[1]).toMatchObject({ method: 'GET', cache: 'no-store', credentials: 'same-origin' });
    for (const [, request] of fetch.mock.calls.slice(1)) {
      expect(request).toMatchObject({ method: 'POST', body, mode: 'same-origin', cache: 'no-store', redirect: 'error' });
      expect(new Headers(request?.headers).get('X-PinPop-CSRF')).toBe(CSRF_A);
      expect(new Headers(request?.headers).get('Idempotency-Key')).toBe(KEY);
    }
    expect(recover).toHaveBeenCalledTimes(1);
  });

  it('rejects arbitrary paths, malformed selections and lost ownership before dispatch', async () => {
    const owner = {} as CommunicationOwner;
    let bound = true;
    const fetch = vi.fn<typeof globalThis.fetch>(async (input) =>
      response(String(input), { schemaVersion: 1, code: 'IDEMPOTENCY_EXPIRED', field: null }, 409));
    const transport = new WebCommunicationTransport({
      fetch, origin: () => ORIGIN, binding: () => bound ? { csrf: CSRF_A } : null,
      recover: async () => false, projectAuth: () => undefined,
    });
    const signal = new AbortController().signal;
    expect((await transport.request({ kind: 'operator-photo-repairs', cursor: '../auth/me' }, signal, owner)).kind)
      .toBe('transport');
    expect((await transport.request({ kind: 'operator-photo-repair-submit', key: KEY, body: '{}' }, signal, owner)).kind)
      .toBe('transport');
    bound = false;
    expect((await transport.request({ kind: 'operator-photo-repair-submit', key: KEY, body }, signal, owner)).kind)
      .toBe('transport');
    expect(fetch).not.toHaveBeenCalled();
    bound = true;
    expect(await transport.request({ kind: 'operator-photo-repair-submit', key: KEY, body }, signal, owner))
      .toMatchObject({ kind: 'response', status: 409 });
  });
});

describe('operator community review transport', () => {
  const opsPath = '/api/v1/ops/community';
  const cursor = '1763520000000000.' + ID;
  const decision = (targetKind: string, action: string) => JSON.stringify({ targetKind, targetId: ID, action });
  const empty = (path: string, headers: Record<string, string> = {}) => {
    const result = new Response(null, { status: 204, headers: { 'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer', ...headers } });
    Object.defineProperty(result, 'url', { value: ORIGIN + path });
    return result;
  };
  const queue = { schemaVersion: 'community-board.v1', serverTime: '2026-11-19T00:00:00Z', items: [], nextCursor: null };

  it('reads the queue, sends a decision with the key and CSRF, and accepts only a bare no-store 204', async () => {
    const owner = {} as CommunicationOwner;
    let decisions = 0;
    const fetch = vi.fn<typeof globalThis.fetch>(async (input, init) => {
      if (init?.method === 'GET') return response(String(input), queue);
      decisions += 1;
      return decisions === 1 ? empty(String(input)) : empty(String(input), { 'Cache-Control': 'private' });
    });
    const transport = new WebCommunicationTransport({
      fetch, origin: () => ORIGIN, binding: (target) => target === owner ? { csrf: CSRF_A } : null,
      recover: async () => false, projectAuth: () => undefined,
    });
    const signal = new AbortController().signal;
    expect(await transport.request({ kind: 'operator-community-reports', cursor }, signal, owner))
      .toMatchObject({ kind: 'response', status: 200, body: { items: [], nextCursor: null } });
    expect(await transport.request({ kind: 'operator-community-moderate', key: KEY, body: decision('POST', 'RESTORE') }, signal, owner))
      .toEqual({ kind: 'response', status: 204, body: null, retryAfterSeconds: null });
    expect(await transport.request({ kind: 'operator-community-moderate', key: KEY, body: decision('POST', 'RESTORE') }, signal, owner))
      .toMatchObject({ kind: 'transport', reason: 'contract', outcomeUnknown: true });
    expect(fetch.mock.calls.map(([path]) => path)).toEqual([`${opsPath}/reports?cursor=${cursor}`, `${opsPath}/moderations`, `${opsPath}/moderations`]);
    const headers = new Headers(fetch.mock.calls[1]?.[1]?.headers);
    expect(headers.get('Idempotency-Key')).toBe(KEY);
    expect(headers.get('X-PinPop-CSRF')).toBe(CSRF_A);
  });

  it('rejects off-route cursors, unknown actions and a user removal before dispatch, and reads the closed operator errors', async () => {
    const owner = {} as CommunicationOwner;
    const fetch = vi.fn<typeof globalThis.fetch>(async (input) => response(String(input), { code: 'OPERATOR_FORBIDDEN', retryable: false }, 403));
    const transport = new WebCommunicationTransport({
      fetch, origin: () => ORIGIN, binding: () => ({ csrf: CSRF_A }), recover: async () => false, projectAuth: () => undefined,
    });
    const signal = new AbortController().signal;
    for (const request of [
      { kind: 'operator-community-reports', cursor: '../support/tickets' },
      { kind: 'operator-community-moderate', key: KEY, body: decision('POST', 'PURGE') },
      { kind: 'operator-community-moderate', key: KEY, body: decision('USER', 'REMOVE') },
      { kind: 'operator-community-moderate', key: 'not-a-key', body: decision('POST', 'DISMISS') },
    ] as const) expect((await transport.request(request, signal, owner)).kind).toBe('transport');
    expect(fetch).not.toHaveBeenCalled();
    expect(await transport.request({ kind: 'operator-community-reports', cursor: null }, signal, owner))
      .toMatchObject({ kind: 'response', status: 403 });
  });
});
