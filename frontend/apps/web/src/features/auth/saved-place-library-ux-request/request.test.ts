import { afterEach, describe, expect, it, vi } from 'vitest';

import {
  requestNeutralSavedPlaceLibrary,
  requestSavedPlaceLibrary,
  requestSavedPlaceLibraryFavorite,
  requestSavedPlaceLibraryFavoriteState,
  requestSavedPlaceLibraryKeywords,
  requestSavedPlaceLibraryRemoval,
} from './request';

const CARD = '19500000-0000-4000-8000-000000000001';
const KEY = '19500000-0000-4000-8000-000000000002';
const CSRF = 'A'.repeat(43);

const emptyList = {
  schemaVersion: 'pinpop-saved-place-library.v1',
  query: {
    category: 'ALL',
    favoriteOnly: false,
    execution: 'ALL',
    sort: 'RECENT',
    timeZone: 'Asia/Seoul',
    weekStart: '2026-09-07',
    weekEndExclusive: '2026-09-14',
  },
  library: { activeTotal: 0 },
  counts: { total: 0, pending: 0, thisWeek: 0, visited: 0 },
  items: [],
  page: { limit: 20, nextCursor: null },
};

function canonicalResponse(
  value: unknown,
  status = 200,
  type = status === 200 ? 'application/json' : 'application/problem+json',
  extra: Record<string, string> = {},
): Response {
  const body = JSON.stringify(value);
  return new Response(body, {
    status,
    headers: {
      'Content-Type': type,
      'Content-Length': String(new TextEncoder().encode(body).byteLength),
      'Cache-Control': 'private, no-store, max-age=0',
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
      ...extra,
    },
  });
}

function authProblemResponse(
  value: unknown,
  status: number,
  extra: Record<string, string> = {},
): Response {
  const body = JSON.stringify(value);
  return new Response(body, {
    status,
    headers: {
      'Content-Type': 'application/problem+json;charset=UTF-8',
      'Content-Length': String(new TextEncoder().encode(body).byteLength),
      'Cache-Control': 'no-store',
      ...extra,
    },
  });
}

describe('saved-place library UX browser request', () => {
  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
  });

  it('uses the existing personal-card keywords selector under NAVER without opting the keywords endpoint into NAVER', async () => {
    vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_PROFILE', 'NAVER_V1');
    vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'false');
    const wire = {
      schemaVersion: 'pinpop-saved-place-library-keywords.v1',
      cardId: CARD,
      totalCount: 0,
      keywords: [],
    };
    const fetch = vi.fn<typeof globalThis.fetch>(async () => canonicalResponse(wire));
    vi.stubGlobal('fetch', fetch);
    await expect(requestSavedPlaceLibraryKeywords(CARD)).resolves.toEqual({ kind: 'success', value: wire });
    expect(fetch).toHaveBeenCalledOnce();
    const [path, options] = fetch.mock.calls[0]!;
    expect(path).toBe(`/api/v2/saved-place-library/cards/${CARD}/keywords?includeUserConfirmed=true`);
    expect(new Headers(options?.headers).has('X-PinPop-Place-Contract')).toBe(false);
  });

  it('keeps a neutral contract denial on the selected path and never retries without the header', async () => {
    const problem = {
      type: 'https://pinpop.example/problems/saved-place-card-query',
      title: 'Saved place card query failed',
      status: 410,
      code: 'PLACE_DATA_EPOCH_EXPIRED',
      retryable: false,
    };
    const fetch = vi.fn<typeof globalThis.fetch>(async () => canonicalResponse(problem, 410));
    vi.stubGlobal('fetch', fetch);
    await expect(requestNeutralSavedPlaceLibrary({ q: '카페 핀팝', favoriteOnly: true })).resolves.toEqual({
      kind: 'problem',
      problem,
    });
    expect(fetch).toHaveBeenCalledOnce();
    const [path, options] = fetch.mock.calls[0]!;
    expect(path).toBe(`/api/v2/saved-place-library?q=${encodeURIComponent('카페 핀팝')}&favoriteOnly=true&limit=20&includeUserConfirmed=true`);
    expect(new Headers(options?.headers).get('X-PinPop-Place-Contract')).toBe('neutral-v2');
  });

  it('uses a bounded same-origin GET and validates the exact query echo', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => canonicalResponse(emptyList));
    vi.stubGlobal('fetch', fetch);

    await expect(requestSavedPlaceLibrary({})).resolves.toEqual({
      kind: 'success',
      value: emptyList,
    });
    expect(fetch).toHaveBeenCalledOnce();
    expect(fetch.mock.calls[0]?.[0]).toBe('/api/v2/saved-place-library');
    expect(fetch.mock.calls[0]?.[1]).toMatchObject({
      method: 'GET',
      cache: 'no-store',
      credentials: 'same-origin',
      redirect: 'error',
    });
    const headers = new Headers(fetch.mock.calls[0]?.[1]?.headers);
    expect(headers.get('Authorization')).toBeNull();
    expect(headers.get('X-PinPop-CSRF')).toBeNull();

    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        canonicalResponse({
          ...emptyList,
          query: { ...emptyList.query, category: 'CAFE' },
        }),
      ),
    );
    await expect(requestSavedPlaceLibrary({ category: 'ALL' })).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: false,
    });
  });

  it('sends one frozen favorite command and requires its matching result ETag', async () => {
    vi.stubGlobal('document', { cookie: `__Host-pinpop_csrf=${CSRF}` });
    const value = {
      schemaVersion: 'pinpop-saved-place-library-favorite.v1',
      cardId: CARD,
      favorite: true,
      revision: 2,
    };
    const fetch = vi.fn<typeof globalThis.fetch>(async () =>
      canonicalResponse(value, 200, 'application/json', { ETag: `"pplc1.${CARD}.2"` }),
    );
    vi.stubGlobal('fetch', fetch);

    await expect(requestSavedPlaceLibraryFavorite(CARD, 1, true, KEY)).resolves.toEqual({
      kind: 'success',
      value,
    });
    expect(fetch.mock.calls[0]?.[0]).toBe(`/api/v2/saved-place-library/cards/${CARD}/favorite`);
    const init = fetch.mock.calls[0]?.[1];
    expect(init?.method).toBe('PUT');
    expect(init?.body).toBe('{"favorite":true}');
    const headers = new Headers(init?.headers);
    expect(headers.get('Idempotency-Key')).toBe(KEY);
    expect(headers.get('If-Match')).toBe(`"pplc1.${CARD}.1"`);
    expect(headers.get('X-PinPop-CSRF')).toBe(CSRF);

    vi.stubGlobal(
      'fetch',
      vi.fn(async () => canonicalResponse(value)),
    );
    await expect(requestSavedPlaceLibraryFavorite(CARD, 1, true, KEY)).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: true,
    });
  });

  it('reads favorite state without mutation headers or CSRF', async () => {
    const value = {
      schemaVersion: 'pinpop-saved-place-library-favorite.v1',
      cardId: CARD,
      favorite: false,
      revision: 7,
    };
    const fetch = vi.fn<typeof globalThis.fetch>(async () =>
      canonicalResponse(value, 200, 'application/json', { ETag: `"pplc1.${CARD}.7"` }),
    );
    vi.stubGlobal('fetch', fetch);
    await expect(requestSavedPlaceLibraryFavoriteState(CARD)).resolves.toEqual({
      kind: 'success',
      value,
    });
    const init = fetch.mock.calls[0]?.[1];
    expect(init?.method).toBe('GET');
    const headers = new Headers(init?.headers);
    expect(headers.get('Idempotency-Key')).toBeNull();
    expect(headers.get('If-Match')).toBeNull();
    expect(headers.get('X-PinPop-CSRF')).toBeNull();
  });

  it('projects exact auth backoff and settles timeout or caller cancellation', async () => {
    vi.useFakeTimers();
    vi.spyOn(Date, 'now').mockReturnValue(1_000);
    const auth = {
      type: 'https://pinpop.example/problems/auth',
      title: 'Authentication request failed',
      status: 503,
      code: 'AUTH_INTERNAL_RETRYABLE',
      retryable: true,
    };
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => authProblemResponse(auth, 503, { 'Retry-After': '60' })),
    );
    await expect(requestSavedPlaceLibrary({})).resolves.toMatchObject({
      kind: 'auth',
      retryNotBeforeEpochMs: 61_000,
    });
    vi.stubGlobal('document', { cookie: `__Host-pinpop_csrf=${CSRF}` });
    vi.stubGlobal(
      'fetch',
      vi.fn(() => new Promise<Response>(() => undefined)),
    );
    const timedOut = requestSavedPlaceLibraryRemoval(CARD, 1, KEY);
    await vi.advanceTimersByTimeAsync(8_000);
    await expect(timedOut).resolves.toEqual({ kind: 'transport', outcomeUnknown: true });

    const abort = new AbortController();
    const cancelled = requestSavedPlaceLibraryRemoval(CARD, 1, KEY, abort.signal);
    abort.abort();
    await expect(cancelled).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });
  });

  it('accepts the AuthProblemWriter no-store profile for one-shot auth recovery', async () => {
    const auth = {
      type: 'https://pinpop.example/problems/auth',
      title: 'Authentication request failed',
      status: 401,
      code: 'AUTH_SIGNUP_CONTINUATION_INVALID',
      retryable: false,
    };
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => authProblemResponse(auth, 401)),
    );

    await expect(requestSavedPlaceLibrary({})).resolves.toEqual({
      kind: 'auth',
      problem: auth,
      retryNotBeforeEpochMs: null,
    });

    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        authProblemResponse(auth, 401, { 'Cache-Control': 'private, no-store, max-age=0' }),
      ),
    );
    await expect(requestSavedPlaceLibrary({})).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: false,
    });
  });
});
