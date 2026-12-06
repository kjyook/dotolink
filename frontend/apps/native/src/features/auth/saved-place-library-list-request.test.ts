import { afterEach, describe, expect, it, vi } from 'vitest';
import { SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS } from '@pinpop/shared/saved-place-card-library-list-client';
import { SAVED_PLACE_LIBRARY_LIST_CAP } from '@pinpop/shared/saved-place-library-ux';
import neutralLibrary from '../../../../../packages/shared/src/saved-place-card-library-list-client/neutral-wire.fixture.json';
import { NativeSocialSourceCapabilities } from '../extraction-jobs/extraction-job-request';

import {
  AuthenticatedNativeSavedPlaceLibraryRequester,
  NativeSavedPlaceLibraryRequestAborted,
} from './saved-place-library-list-request';

const ORIGIN = 'https://api.pinpop.test';
const ACCESS = `pp_at_v1.${'A'.repeat(43)}`;
const CARD = '19500000-0000-4000-8000-000000000001';
const KEY = '19500000-0000-4000-8000-000000000002';
const LIST = {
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

const canonical = (body: unknown, extra: Record<string, string> = {}) => {
  const encoded = JSON.stringify(body);
  return new Response(encoded, {
    status: 200,
    headers: {
      'Content-Type': 'application/json',
      'Content-Length': String(new TextEncoder().encode(encoded).byteLength),
      'Cache-Control': 'private, no-store, max-age=0',
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
      ...extra,
    },
  });
};

const requester = (fetch: typeof globalThis.fetch) =>
  new AuthenticatedNativeSavedPlaceLibraryRequester({ apiOrigin: ORIGIN, fetch });

const expiredProblem = {
  type: 'https://pinpop.example/problems/auth',
  title: 'Authentication request failed',
  status: 401,
  code: 'AUTH_ACCESS_EXPIRED',
  retryable: true,
};

function expiredResponse(contentType: string, extra: Record<string, string> = {}) {
  const body = JSON.stringify(expiredProblem);
  return new Response(body, {
    status: 401,
    headers: {
      'Content-Type': contentType,
      'Content-Length': String(new TextEncoder().encode(body).byteLength),
      'Cache-Control': 'no-store',
      ...extra,
    },
  });
}

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllEnvs();
});

describe('Native saved-place private requester', () => {
  it.each([false, true])(
    'accepts reordered Naver keyword responses with shared enrichment %s',
    async (sharedEnrichmentEnabled) => {
      const keywords = {
        keywords: ['데이트', '카페', '데이트'],
        totalCount: 3,
        cardId: CARD,
        schemaVersion: 'pinpop-saved-place-library-keywords.v1',
      };
      const fetch = vi.fn<typeof globalThis.fetch>(async () => canonical(keywords));
      const client = new AuthenticatedNativeSavedPlaceLibraryRequester({
        apiOrigin: ORIGIN,
        fetch: fetch as unknown as typeof globalThis.fetch,
        placeProfile: 'NAVER_V1',
        sharedEnrichmentEnabled,
      });
      await expect(client.requestKeywords(ACCESS, CARD)).resolves.toEqual({
        kind: 'success',
        value: keywords,
      });
      expect(String(fetch.mock.calls[0]![0])).toContain(`/cards/${CARD}/keywords?`);
      const headers = fetch.mock.calls[0]![1]!.headers as Record<string, string>;
      expect(headers['X-PinPop-Place-Contract']).toBe('neutral-v2');
      expect(headers['X-PinPop-Enrichment-Contract']).toBe(
        sharedEnrichmentEnabled ? 'shared-place-v1' : undefined,
      );
      for (const invalid of [
        { ...keywords, cardId: KEY },
        { ...keywords, totalCount: 2 },
        { ...keywords, unexpected: true },
      ]) {
        fetch.mockResolvedValueOnce(canonical(invalid));
        await expect(client.requestKeywords(ACCESS, CARD)).resolves.toEqual({
          kind: 'transport',
          outcomeUnknown: false,
        });
      }
    },
  );

  it('adds map opt-in to library and keywords while preserving explicit user-confirmed opt-in', async () => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED', '1');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'false');
    const fetch = vi.fn<typeof globalThis.fetch>(async () => canonical(LIST));
    const client = requester(fetch as typeof globalThis.fetch);
    await client.requestList(ACCESS, { includeUserConfirmed: true });
    expect(String(fetch.mock.calls[0]![0])).toContain('includeMapSaved=true');
    expect(String(fetch.mock.calls[0]![0])).toContain('includeUserConfirmed=true');
    await client.requestKeywords(ACCESS, CARD);
    expect(String(fetch.mock.calls[1]![0])).toContain('includeMapSaved=true');
  });
  it.each([
    'application/problem+json',
    'application/problem+json;charset=UTF-8',
    'application/problem+json; charset=utf-8',
    'Application/Problem+JSON; Charset="UTF-8"',
  ])('preserves Auth expiry from %s for list and favorite reads', async (contentType) => {
    const transport = vi.fn(async () => expiredResponse(contentType));
    const client = requester(transport);
    const expected = { kind: 'auth-problem', problem: expiredProblem, retryAfterSeconds: null };
    await expect(client.requestList(ACCESS, {})).resolves.toEqual(expected);
    await expect(client.requestFavoriteState(ACCESS, CARD)).resolves.toEqual(expected);
    // Only the Auth runtime may recover a session; the adapter never retries itself.
    expect(transport).toHaveBeenCalledTimes(2);
  });

  it.each([
    'application/json;charset=UTF-8',
    'text/html',
    'application/problem+json;charset=ISO-8859-1',
    'application/problem+json;charset=UTF-16',
    'application/problem+json;charset=UTF-8;charset=UTF-8',
    'application/problem+json;charset=UTF-8;extra=1',
    'application/problem+json;extra=1',
    'application/problem+json;',
    'application/problem+json;charset=',
    'application/problem+json,application/problem+json',
  ])('rejects unsupported or ambiguous Auth media type %s', async (contentType) => {
    const client = requester(vi.fn(async () => expiredResponse(contentType)));
    await expect(client.requestFavoriteState(ACCESS, CARD)).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: false,
    });
  });

  it.each([{ 'Cache-Control': 'public' }, { 'Content-Length': '1' }] as Record<string, string>[])(
    'retains Auth cache and exact byte-length checks with UTF-8 media',
    async (headers) => {
      const client = requester(
        vi.fn(async () => expiredResponse('application/problem+json;charset=UTF-8', headers)),
      );
      await expect(client.requestFavoriteState(ACCESS, CARD)).resolves.toEqual({
        kind: 'transport',
        outcomeUnknown: false,
      });
    },
  );

  it('uses the exact Bearer-only v2 list transport and validates the private envelope', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => canonical(LIST));
    await expect(
      requester(fetch as unknown as typeof globalThis.fetch).requestList(ACCESS, {}),
    ).resolves.toEqual({
      kind: 'success',
      value: LIST,
    });
    expect(fetch).toHaveBeenCalledWith(`${ORIGIN}/api/v2/saved-place-library`, {
      method: 'GET',
      body: undefined,
      cache: 'no-store',
      credentials: 'omit',
      redirect: 'error',
      headers: {
        Accept: 'application/json, application/problem+json',
        Authorization: `Bearer ${ACCESS}`,
      },
      signal: expect.any(AbortSignal),
    });
  });

  it('rejects incomplete headers and decoded length mismatches', async () => {
    const missing = vi.fn<typeof globalThis.fetch>(async () => {
      const response = canonical(LIST);
      response.headers.delete('Pragma');
      return response;
    });
    await expect(
      requester(missing as unknown as typeof globalThis.fetch).requestList(ACCESS, {}),
    ).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: false,
    });
    const wrongLength = vi.fn<typeof globalThis.fetch>(async () =>
      canonical(LIST, { 'Content-Length': '1' }),
    );
    await expect(
      requester(wrongLength as unknown as typeof globalThis.fetch).requestList(ACCESS, {}),
    ).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: false,
    });
  });

  it('requires exact media and forbidden-ETag framing while validating fallback bytes and UTF-8', async () => {
    const rejectedHeaders: Record<string, string>[] = [
      { 'Content-Type': 'application/json; charset=utf-8' },
      { 'Content-Type': 'Application/JSON' },
      { ETag: '"unexpected"' },
    ];
    for (const headers of rejectedHeaders) {
      await expect(
        requester(vi.fn(async () => canonical(LIST, headers))).requestList(ACCESS, {}),
      ).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });
    }

    const encoded = new TextEncoder().encode(JSON.stringify(LIST));
    const fallback = {
      arrayBuffer: async () => encoded.buffer,
      body: null,
      headers: new Headers({
        'Content-Type': 'application/json',
        'Content-Length': String(encoded.byteLength),
        'Cache-Control': 'private, no-store, max-age=0',
        Pragma: 'no-cache',
        'X-Content-Type-Options': 'nosniff',
      }),
      redirected: false,
      status: 200,
      url: '',
    } as Response;
    await expect(requester(vi.fn(async () => fallback)).requestList(ACCESS, {})).resolves.toEqual({
      kind: 'success',
      value: LIST,
    });

    const invalidUtf8 = new Response(Uint8Array.of(0xff), {
      status: 200,
      headers: {
        'Content-Type': 'application/json',
        'Content-Length': '1',
        'Cache-Control': 'private, no-store, max-age=0',
        Pragma: 'no-cache',
        'X-Content-Type-Options': 'nosniff',
      },
    });
    await expect(
      requester(vi.fn(async () => invalidUtf8)).requestList(ACCESS, {}),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });
  });

  it('bounds actual list bytes and validates keyword/card identity', async () => {
    const oversize = new Uint8Array(SAVED_PLACE_LIBRARY_LIST_CAP + 1);
    await expect(
      requester(
        vi.fn(
          async () =>
            new Response(oversize, {
              status: 200,
              headers: {
                'Content-Type': 'application/json',
                'Content-Length': String(oversize.byteLength),
                'Cache-Control': 'private, no-store, max-age=0',
                Pragma: 'no-cache',
                'X-Content-Type-Options': 'nosniff',
              },
            }),
        ),
      ).requestList(ACCESS, {}),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });

    const keywords = {
      schemaVersion: 'pinpop-saved-place-library-keywords.v1',
      cardId: CARD,
      totalCount: 2,
      keywords: ['카페', '데이트'],
    };
    const fetch = vi.fn<typeof globalThis.fetch>(async () => canonical(keywords));
    await expect(
      requester(fetch as unknown as typeof globalThis.fetch).requestKeywords(ACCESS, CARD),
    ).resolves.toEqual({
      kind: 'success',
      value: keywords,
    });
    expect(fetch.mock.calls[0]?.[0]).toBe(
      `${ORIGIN}/api/v2/saved-place-library/cards/${CARD}/keywords`,
    );
    await expect(
      requester(vi.fn(async () => canonical({ ...keywords, cardId: KEY }))).requestKeywords(
        ACCESS,
        CARD,
      ),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });
  });

  it('freezes the exact favorite key, If-Match, and body at the adapter boundary', async () => {
    const result = {
      schemaVersion: 'pinpop-saved-place-library-favorite.v1',
      cardId: CARD,
      favorite: true,
      revision: 2,
    };
    const fetch = vi.fn<typeof globalThis.fetch>(async () =>
      canonical(result, { ETag: `"pplc1.${CARD}.2"` }),
    );
    await expect(
      requester(fetch as unknown as typeof globalThis.fetch).requestFavorite(
        ACCESS,
        CARD,
        1,
        true,
        KEY,
      ),
    ).resolves.toEqual({
      kind: 'success',
      value: result,
    });
    expect(fetch.mock.calls[0]?.[1]).toMatchObject({
      method: 'PUT',
      body: '{"favorite":true}',
      headers: expect.objectContaining({
        'Idempotency-Key': KEY,
        'If-Match': `"pplc1.${CARD}.1"`,
      }),
    });

    await expect(
      requester(
        vi.fn(async () => canonical({ ...result, revision: 1 }, { ETag: `"pplc1.${CARD}.1"` })),
      ).requestFavorite(ACCESS, CARD, 1, true, KEY),
    ).resolves.toMatchObject({ kind: 'success', value: { revision: 1 } });
    await expect(
      requester(
        vi.fn(async () => canonical({ ...result, revision: 3 }, { ETag: `"pplc1.${CARD}.3"` })),
      ).requestFavorite(ACCESS, CARD, 1, true, KEY),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: true });
  });

  it('keeps removal identity frozen and treats every dispatched mutation redirect as unknown', async () => {
    const removal = {
      schemaVersion: 'pinpop-saved-place-library-removal.v1',
      cardId: CARD,
      storageState: 'REMOVED',
      revision: 3,
    };
    const redirected = canonical(removal, { ETag: `"pplc1.${CARD}.3"` });
    Object.defineProperty(redirected, 'redirected', { value: true });
    await expect(
      requester(vi.fn(async () => redirected)).requestRemoval(ACCESS, CARD, 2, KEY),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: true });
    await expect(
      requester(
        vi.fn(async () => {
          throw new Error("fetch failed: Redirect is not allowed when redirect mode is 'error'");
        }),
      ).requestRemoval(ACCESS, CARD, 2, KEY),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: true });

    const fetch = vi.fn<typeof globalThis.fetch>(async () =>
      canonical(removal, { ETag: `"pplc1.${CARD}.3"` }),
    );
    await expect(
      requester(fetch as unknown as typeof globalThis.fetch).requestRemoval(ACCESS, CARD, 2, KEY),
    ).resolves.toEqual({
      kind: 'success',
      value: removal,
    });
    await expect(
      requester(
        vi.fn(async () => canonical({ ...removal, revision: 4 }, { ETag: `"pplc1.${CARD}.4"` })),
      ).requestRemoval(ACCESS, CARD, 2, KEY),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: true });
    expect(fetch.mock.calls[0]?.[1]).toMatchObject({
      method: 'DELETE',
      body: undefined,
      headers: expect.objectContaining({
        'Idempotency-Key': KEY,
        'If-Match': `"pplc1.${CARD}.2"`,
      }),
    });
  });

  it('keeps library and Auth response namespaces distinct', async () => {
    const problemResponse = (body: unknown, headers: Record<string, string>) => {
      const encoded = JSON.stringify(body);
      return new Response(encoded, {
        status: 503,
        headers: {
          'Content-Type': 'application/problem+json',
          'Content-Length': String(new TextEncoder().encode(encoded).byteLength),
          ...headers,
        },
      });
    };
    const libraryProblem = {
      type: 'https://pinpop.example/problems/saved-place-library',
      title: 'Saved place library request failed',
      status: 503,
      code: 'SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE',
      retryable: true,
    };
    await expect(
      requester(
        vi.fn(async () =>
          problemResponse(libraryProblem, {
            'Cache-Control': 'private, no-store, max-age=0',
            Pragma: 'no-cache',
            'X-Content-Type-Options': 'nosniff',
          }),
        ),
      ).requestList(ACCESS, {}),
    ).resolves.toEqual({ kind: 'problem', problem: libraryProblem });

    await expect(
      requester(
        vi.fn(async () =>
          problemResponse(libraryProblem, {
            'Content-Type': 'application/problem+json;charset=UTF-8',
            'Cache-Control': 'private, no-store, max-age=0',
            Pragma: 'no-cache',
            'X-Content-Type-Options': 'nosniff',
          }),
        ),
      ).requestList(ACCESS, {}),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });

    const authProblem = {
      type: 'https://pinpop.example/problems/auth',
      title: 'Authentication request failed',
      status: 503,
      code: 'AUTH_PROVIDER_UNAVAILABLE',
      retryable: true,
    };
    await expect(
      requester(
        vi.fn(async () => problemResponse(authProblem, { 'Cache-Control': 'no-store' })),
      ).requestList(ACCESS, {}),
    ).resolves.toEqual({
      kind: 'auth-problem',
      problem: authProblem,
      retryAfterSeconds: null,
    });
  });

  it('settles at the hard deadline and distinguishes caller cancellation', async () => {
    vi.useFakeTimers();
    const fetch = vi.fn<typeof globalThis.fetch>(() => new Promise(() => undefined));
    const timed = requester(fetch as unknown as typeof globalThis.fetch).requestList(ACCESS, {});
    await vi.advanceTimersByTimeAsync(SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS);
    await expect(timed).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: false,
      reason: 'timeout',
    });

    const mutation = requester(fetch as unknown as typeof globalThis.fetch).requestFavorite(
      ACCESS,
      CARD,
      1,
      true,
      KEY,
    );
    await vi.advanceTimersByTimeAsync(SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS);
    await expect(mutation).resolves.toEqual({ kind: 'transport', outcomeUnknown: true });

    const abort = new AbortController();
    const cancelled = requester(fetch as unknown as typeof globalThis.fetch).requestList(
      ACCESS,
      {},
      abort.signal,
    );
    abort.abort();
    await expect(cancelled).rejects.toBeInstanceOf(NativeSavedPlaceLibraryRequestAborted);
  });
});

describe('Native exact recent-visits read transport', () => {
  const visits = {
    schemaVersion: 'pinpop-saved-place-recent-visits.v1',
    totalVisitCount: 11,
    visits: [],
  };
  it('uses one bodyless, owner-free GET and passes canonical bytes to the Shared reader', async () => {
    const transport = vi.fn<typeof fetch>(async () => canonical(visits));
    await expect(
      requester(transport as unknown as typeof globalThis.fetch).requestRecentVisits(ACCESS),
    ).resolves.toEqual({
      kind: 'success',
      value: visits,
    });
    expect(transport).toHaveBeenCalledExactlyOnceWith(
      `${ORIGIN}/api/v2/saved-place-library/recent-visits`,
      {
        method: 'GET',
        body: undefined,
        cache: 'no-store',
        credentials: 'omit',
        redirect: 'error',
        headers: {
          Accept: 'application/json, application/problem+json',
          Authorization: `Bearer ${ACCESS}`,
        },
        signal: expect.any(AbortSignal),
      },
    );
  });
  it.each([
    { 'Content-Length': '1' },
    { 'Cache-Control': 'public' },
    { ETag: '"unexpected"' },
    { 'Content-Type': 'application/json; charset=utf-8' },
  ] as Record<string, string>[])('rejects noncanonical private framing %j', async (headers) => {
    await expect(
      requester(vi.fn(async () => canonical(visits, headers))).requestRecentVisits(ACCESS),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });
  });
  it.each([
    { ...visits, totalVisitCount: -1 },
    { ...visits, totalVisitCount: 1.5 },
    { ...visits, owner: 'forbidden' },
    { totalVisitCount: 11, schemaVersion: visits.schemaVersion, visits: [] },
    {
      ...visits,
      visits: [
        { visitId: KEY, cardId: CARD, displayName: 'place', visitedAt: '2026-10-03T00:00:00Z' },
      ],
    },
    {
      ...visits,
      visits: Array(11).fill({
        visitId: KEY,
        cardId: CARD,
        displayName: 'place',
        visitedAt: '2026-10-03T00:00:00.000000Z',
      }),
    },
  ])('rejects malformed or unsupported wire data', async (body) => {
    await expect(
      requester(vi.fn(async () => canonical(body))).requestRecentVisits(ACCESS),
    ).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });
  });
  it('bounds the stream and retains caller abort/deadline without retrying', async () => {
    const oversized = vi.fn(async () => canonical({ ...visits, padding: 'x'.repeat(65536) }));
    await expect(requester(oversized).requestRecentVisits(ACCESS)).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: false,
    });
    vi.useFakeTimers();
    const transport = vi.fn<typeof fetch>(() => new Promise(() => undefined));
    const signal = new AbortController();
    const canceled = requester(transport as unknown as typeof globalThis.fetch).requestRecentVisits(
      ACCESS,
      signal.signal,
    );
    const rejected = expect(canceled).rejects.toBeInstanceOf(NativeSavedPlaceLibraryRequestAborted);
    signal.abort();
    await rejected;
    const timeout = requester(transport as unknown as typeof globalThis.fetch).requestRecentVisits(
      ACCESS,
    );
    await vi.advanceTimersByTimeAsync(SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS);
    await expect(timeout).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });
    expect(transport).toHaveBeenCalledTimes(2);
  });
});

describe('library response follows the effective query schema', () => {
  it.each([
    ['false', true, 'pinpop-saved-place-library.v2'],
    ['true', false, 'pinpop-saved-place-library.v2'],
    ['false', false, 'pinpop-saved-place-library.v1'],
  ] as const)(
    'quality %s and includeUserConfirmed %s read %s',
    async (flag, includeUserConfirmed, schemaVersion) => {
      vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', flag);
      const value = { ...LIST, schemaVersion, page: { ...LIST.page, limit: 1 } };
      const fetch = vi.fn(async (_input: unknown) => canonical(value));
      const result = await requester(fetch).requestList(ACCESS, {
        limit: 1,
        ...(includeUserConfirmed ? { includeUserConfirmed: true } : {}),
      });
      expect(result).toEqual({ kind: 'success', value });
      const url = String(vi.mocked(fetch).mock.calls[0]?.[0]);
      expect(url.includes('includeUserConfirmed=true')).toBe(schemaVersion.endsWith('.v2'));
    },
  );
});


const VENUE_HEADER = {'X-PinPop-Library-Filters': 'venue-v1'};
const EPOCH = '19500000-0000-4000-8000-000000000004';
const neutralVenuePage = (category: 'ALL' | 'HOTEL' | 'LEISURE', sort = 'RECENT', dataEpoch = EPOCH) => ({
  ...LIST, schemaVersion: 'saved-place-library.neutral.v2', dataEpoch,
  query: {...LIST.query, category, sort, regionCode: null},
});

function neutralQueryInvalid(code = 'PLACE_CARD_QUERY_INVALID', status = 400) {
  const response = canonical({type: 'https://pinpop.example/problems/saved-place-card-query',
    title: 'Saved place card query failed', status, code, retryable: false}, {'Content-Type': 'application/problem+json'});
  return new Response(response.body, {status, headers: response.headers});
}

type VenueFetch = (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;
const neutralRequester = (fetch: VenueFetch) =>
  new AuthenticatedNativeSavedPlaceLibraryRequester({apiOrigin: ORIGIN, fetch, placeProfile: 'NAVER_V1'});

it('pages through mixed social sources under OFF and resumes the legacy projection on an older server', async () => {
  const cursor = 'pplq1.test.x.y';
  const youtube = {platform: 'YOUTUBE', url: 'https://www.youtube.com/watch?v=DemoPlace3X'};
  const instagram = {platform: 'INSTAGRAM', url: 'https://www.instagram.com/p/DemoPlace2X/'};
  const [first, second, third] = neutralLibrary.items;
  const echo = {'X-PinPop-Source-Contract': 'social-v2'};
  const publicFetch = vi.fn<VenueFetch>()
    .mockResolvedValueOnce(canonical({schemaVersion: 'extraction-source-capabilities.v2', tiktokAdmission: 'ENABLED', youtubeAdmission: 'DISABLED'}, echo))
    .mockResolvedValueOnce(canonical({schemaVersion: 'extraction-source-capabilities.v1', tiktokAdmission: 'DISABLED'}));
  const transport = vi.fn<VenueFetch>()
    .mockResolvedValueOnce(canonical({...neutralLibrary, schemaVersion: 'saved-place-library.social.v2',
      items: [{...first, primarySource: youtube}, {...second, primarySource: instagram}], page: {limit: 2, nextCursor: cursor}}, echo))
    .mockResolvedValueOnce(canonical({...neutralLibrary, schemaVersion: 'saved-place-library.social.v2',
      items: [{...third, primarySource: null}], page: {limit: 2, nextCursor: null}}, echo))
    .mockResolvedValueOnce(canonical({...neutralLibrary, items: [first, second], page: {limit: 2, nextCursor: cursor}}));
  const socialCapabilities = new NativeSocialSourceCapabilities(ORIGIN, publicFetch);
  const client = new AuthenticatedNativeSavedPlaceLibraryRequester({apiOrigin: ORIGIN, fetch: transport, placeProfile: 'NAVER_V1', socialCapabilities});
  const page = await client.requestList(ACCESS, {limit: 2});
  expect(page).toMatchObject({kind: 'success', value: {sourceContract: 'social-v2', page: {nextCursor: cursor},
    items: [{cardId: first!.cardId, primarySource: youtube}, {cardId: second!.cardId, primarySource: instagram}]}});
  if (page.kind !== 'success') throw new Error('Expected first page');
  await expect(client.requestList(ACCESS, {limit: 2, cursor: page.value.page.nextCursor})).resolves
    .toMatchObject({kind: 'success', value: {sourceContract: 'social-v2', page: {nextCursor: null},
      items: [{cardId: third!.cardId, primarySource: null}]}});
  socialCapabilities.invalidate();
  const previous = await client.requestList(ACCESS, {limit: 2});
  if (previous.kind !== 'success') throw new Error('Expected legacy page');
  expect(previous.value.sourceContract).toBeUndefined();
  expect(previous.value.items.map(row => row.cardId)).toEqual([first!.cardId, second!.cardId]);
  expect(transport.mock.calls.map(([url, init]) => [new URL(String(url)).searchParams.get('cursor'),
    new Headers(init?.headers).get('X-PinPop-Source-Contract'), new Headers(init?.headers).get('Authorization')])).toEqual([
    [null, 'social-v2', `Bearer ${ACCESS}`], [cursor, 'social-v2', `Bearer ${ACCESS}`], [null, 'tiktok-v1', `Bearer ${ACCESS}`],
  ]);
  expect(publicFetch).toHaveBeenCalledTimes(2);
});

const unsupportedVenueHeaders: Record<string, string>[] = [
  {}, {'X-PinPop-Library-Filters': 'venue-v2'}, {'X-PinPop-Library-Filters': 'venue-v1, venue-v1'},
];
it.each(unsupportedVenueHeaders)(
  'requires the exact capability header before exposing Archive venues for %j', async (headers) => {
    const transport = vi.fn<VenueFetch>().mockResolvedValueOnce(canonical(neutralVenuePage('ALL'), headers));
    const response = await neutralRequester(transport).requestList(ACCESS, {});
    expect(response.kind).toBe('success');
    if (response.kind === 'success') expect(response.value.venueFilters).toBeUndefined();
    expect(transport).toHaveBeenCalledOnce();
  },
);

it('accepts fresh Hotel and Leisure pages from a supporting server', async () => {
  const transport = vi.fn<VenueFetch>()
    .mockResolvedValueOnce(canonical(neutralVenuePage('HOTEL'), VENUE_HEADER))
    .mockResolvedValueOnce(canonical(neutralVenuePage('LEISURE'), VENUE_HEADER));
  const client = neutralRequester(transport);
  for (const category of ['HOTEL', 'LEISURE'] as const) {
    await expect(client.requestList(ACCESS, {category})).resolves.toMatchObject({
      kind: 'success', value: {query: {category}, dataEpoch: EPOCH, venueFilters: true},
    });
  }
  expect(transport.mock.calls.map(([url]) => new URL(String(url)).searchParams.get('category'))).toEqual(['HOTEL', 'LEISURE']);
});

it.each(['400', '200'] as const)('probes once after venue %s and falls back in the same scope', async (kind) => {
  const transport = vi.fn<VenueFetch>()
    .mockResolvedValueOnce(kind === '400' ? neutralQueryInvalid() : canonical(neutralVenuePage('HOTEL', 'NAME')))
    .mockResolvedValueOnce(canonical(neutralVenuePage('ALL', 'NAME')));
  const client = neutralRequester(transport);
  await expect(client.requestList(ACCESS, {category: 'HOTEL', q: '서울 호텔', sort: 'NAME', cursor: 'pplq1.test.x.y'}, undefined, EPOCH))
    .resolves.toMatchObject({kind: 'success', value: {query: {category: 'ALL', sort: 'NAME'}}});
  expect(transport).toHaveBeenCalledTimes(2);
  const [original, probe] = transport.mock.calls.map(([url]) => new URL(String(url)).searchParams);
  expect(original?.get('cursor')).toBe('pplq1.test.x.y');
  expect(probe?.get('cursor')).toBeNull();
  expect(probe?.get('q')).toBe('서울 호텔');
  expect(probe?.get('sort')).toBe('NAME');
  for (const [, options] of transport.mock.calls) expect(new Headers(options?.headers).get('Authorization')).toBe(`Bearer ${ACCESS}`);
});

it('keeps the venue result or failure when a supporting replica answers the probe', async () => {
  const transport = vi.fn<VenueFetch>()
    .mockResolvedValueOnce(canonical(neutralVenuePage('LEISURE')))
    .mockResolvedValueOnce(canonical(neutralVenuePage('ALL'), VENUE_HEADER))
    .mockResolvedValueOnce(neutralQueryInvalid())
    .mockResolvedValueOnce(canonical(neutralVenuePage('ALL'), VENUE_HEADER));
  const client = neutralRequester(transport);
  await expect(client.requestList(ACCESS, {category: 'LEISURE'}, undefined, EPOCH)).resolves.toMatchObject({
    kind: 'success', value: {query: {category: 'LEISURE'}, venueFilters: true},
  });
  await expect(client.requestList(ACCESS, {category: 'LEISURE'}, undefined, EPOCH)).resolves.toMatchObject({
    kind: 'problem', problem: {code: 'SAVED_PLACE_LIBRARY_REQUEST_INVALID'},
  });
  expect(transport).toHaveBeenCalledTimes(4);
});

it('rejects a different-epoch probe and leaves unrelated failures on the existing path', async () => {
  const transport = vi.fn<VenueFetch>()
    .mockResolvedValueOnce(neutralQueryInvalid())
    .mockResolvedValueOnce(canonical(neutralVenuePage('ALL', 'RECENT', CARD)))
    .mockResolvedValueOnce(neutralQueryInvalid('PLACE_CARD_CURSOR_INVALID'))
    .mockResolvedValueOnce(neutralQueryInvalid('PLACE_CAPABILITY_UNAVAILABLE', 503))
    .mockResolvedValueOnce(expiredResponse('application/problem+json'));
  const client = neutralRequester(transport);
  await expect(client.requestList(ACCESS, {category: 'HOTEL'}, undefined, EPOCH)).resolves.toMatchObject({kind: 'transport'});
  await expect(client.requestList(ACCESS, {category: 'HOTEL'}, undefined, EPOCH)).resolves.toMatchObject({kind: 'transport'});
  await expect(client.requestList(ACCESS, {category: 'HOTEL'}, undefined, EPOCH)).resolves.toMatchObject({kind: 'transport'});
  await expect(client.requestList(ACCESS, {category: 'HOTEL'}, undefined, EPOCH)).resolves.toMatchObject({kind: 'auth-problem'});
  expect(transport).toHaveBeenCalledTimes(5);
});
