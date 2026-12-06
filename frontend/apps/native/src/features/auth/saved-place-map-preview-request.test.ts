import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  buildSavedPlaceMapPreviewV2Request,
  SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS,
} from '@pinpop/shared/saved-place-map-preview';

import {
  AuthenticatedNativeSavedPlaceMapPreviewRequester,
  SavedPlaceMapPreviewRequestAborted,
} from './saved-place-map-preview-request';

import neutralMapWire from '../../../../../packages/shared/src/saved-place-map-preview/neutral-wire.fixture.json';

const TOKEN = 'pp_at_v1.' + 'A'.repeat(43);
const requestSavedPlaceMapPreview = (
  request: Parameters<AuthenticatedNativeSavedPlaceMapPreviewRequester['request']>[1],
  signal?: AbortSignal,
) =>
  new AuthenticatedNativeSavedPlaceMapPreviewRequester({
    apiOrigin: 'https://api.pinpop.example',
    fetch: globalThis.fetch,
  }).request(TOKEN, request, signal);

const parseDeadlineProbe = vi.hoisted(() => ({ advanceMs: 0 }));

vi.mock('@pinpop/shared/saved-place-map-preview', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@pinpop/shared/saved-place-map-preview')>();
  const advanceParseClock = () => {
    if (parseDeadlineProbe.advanceMs > 0) {
      vi.advanceTimersByTime(parseDeadlineProbe.advanceMs);
    }
  };

  return {
    ...actual,
    parseSavedPlaceMapPreviewProblem: (
      ...args: Parameters<typeof actual.parseSavedPlaceMapPreviewProblem>
    ) => {
      advanceParseClock();
      return actual.parseSavedPlaceMapPreviewProblem(...args);
    },
    parseSavedPlaceMapPreviewV2Response: (
      ...args: Parameters<typeof actual.parseSavedPlaceMapPreviewV2Response>
    ) => {
      advanceParseClock();
      return actual.parseSavedPlaceMapPreviewV2Response(...args);
    },
  };
});

const item = {
  cardId: '10000000-0000-4000-8000-000000000156',
  displayName: '핀팝 카페',
  displayAddress: '서울 성동구 가상길 1',
  longitude: '126.978000000000000',
  latitude: '37.566500000000000',
  libraryCategory: 'CAFE',
  displayCategoryLabel: '카페',
  displayKeywords: ['딸기 라떼'],
} as const;

const success = {
  schemaVersion: 'pinpop-saved-place-map-preview.v2',
  items: [item],
  page: { limit: 100, nextCursor: null },
} as const;

function response(body: unknown, status = 200, contentType = 'application/json'): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': contentType },
  });
}

describe('saved-place map preview Native request', () => {
  afterEach(() => {
    parseDeadlineProbe.advanceMs = 0;
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
  });

  it.each([
    {contentType: 'application/json', accepted: true},
    {contentType: 'Application/JSON; charset=utf-8', accepted: true},
    {contentType: 'text/plain', accepted: false},
    {contentType: 'text/html', accepted: false},
    {contentType: 'application/problem+json', accepted: false},
    {contentType: null, accepted: false},
  ])('checks neutral success media type $contentType before returning map data', async ({contentType, accepted}) => {
    const fetcher = vi.fn<typeof fetch>().mockResolvedValue(new Response(new TextEncoder().encode(JSON.stringify(neutralMapWire)), {
      headers: {'Cache-Control': 'private, no-store, max-age=0', Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff', ...(contentType === null ? {} : {'Content-Type': contentType})},
    }));
    const requester = new AuthenticatedNativeSavedPlaceMapPreviewRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
    const result = await requester.request(TOKEN, buildSavedPlaceMapPreviewV2Request(null, false, true));
    expect(result).toMatchObject(accepted ? {kind: 'success', response: {schemaVersion: 'saved-place-map.neutral.v2'}} : {kind: 'failure', reason: 'INVALID_RESPONSE'});
    expect(fetcher).toHaveBeenCalledOnce();
  });

  it('accepts a neutral problem media type with charset without mistaking it for map data', async () => {
    const problem = {type: 'https://pinpop.example/problems/saved-place-map-preview', title: 'Saved place map preview failed',
      status: 503, code: 'PLACE_CAPABILITY_UNAVAILABLE', retryable: false};
    const completed = response(problem, 503, 'Application/Problem+JSON; charset=utf-8');
    completed.headers.set('Cache-Control', 'private, no-store, max-age=0'); completed.headers.set('Pragma', 'no-cache'); completed.headers.set('X-Content-Type-Options', 'nosniff');
    const fetcher = vi.fn<typeof fetch>().mockResolvedValue(completed);
    const requester = new AuthenticatedNativeSavedPlaceMapPreviewRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
    expect(await requester.request(TOKEN, buildSavedPlaceMapPreviewV2Request(null, false, true))).toEqual({kind: 'failure', reason: 'HTTP', problem});
    expect(fetcher).toHaveBeenCalledOnce();
  });

  it.each(['private, no-store', 'private, no-store, max-age=0'])('accepts actual backend neutral map cache policy %s', async cachePolicy => {
    const headers = {'Content-Type': 'application/json', 'Cache-Control': cachePolicy, Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff'};
    const fetcher = vi.fn<typeof fetch>().mockResolvedValue(new Response(JSON.stringify(neutralMapWire), {headers}));
    const requester = new AuthenticatedNativeSavedPlaceMapPreviewRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
    expect(await requester.request(TOKEN, buildSavedPlaceMapPreviewV2Request(null, false, true))).toMatchObject({kind: 'success'});
  });

  it.each([
    {header: 'Cache-Control', value: null}, {header: 'Cache-Control', value: 'public, max-age=60'},
    {header: 'Pragma', value: null}, {header: 'X-Content-Type-Options', value: null},
    {header: 'ETag', value: '"cached"'}, {header: 'ETag', value: ''},
  ])('rejects neutral private-map metadata $header=$value', async ({header, value}) => {
    const headers = new Headers({'Content-Type': 'application/json', 'Cache-Control': 'private, no-store, max-age=0', Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff'});
    if (value === null) headers.delete(header); else headers.set(header, value);
    const fetcher = vi.fn<typeof fetch>().mockResolvedValue(new Response(JSON.stringify(neutralMapWire), {headers}));
    const requester = new AuthenticatedNativeSavedPlaceMapPreviewRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
    expect(await requester.request(TOKEN, buildSavedPlaceMapPreviewV2Request(null, false, true))).toEqual({kind: 'failure', reason: 'INVALID_RESPONSE'});
    expect(fetcher).toHaveBeenCalledOnce();
    expect(fetcher.mock.calls[0]?.[1]?.signal?.aborted).toBe(true);
  });

  it('keeps map opt-in on first and continuation requests and rejects its absence when enabled', async () => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED', '1');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'false');
    const fetch = vi.fn<typeof globalThis.fetch>(async () => response(success));
    vi.stubGlobal('fetch', fetch);
    await requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request(null, false, true));
    await requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request('next', false, true));
    expect(fetch.mock.calls.map((call) => call[0])).toEqual([
      'https://api.pinpop.example/api/v2/saved-place-map-pins?includeAddress=true&includeMapSaved=true',
      'https://api.pinpop.example/api/v2/saved-place-map-pins?cursor=next&includeAddress=true&includeMapSaved=true',
    ]);
    await requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request());
    expect(fetch).toHaveBeenCalledTimes(2);
  });

  it('uses only the Bearer GET contract for the address opt-in first page and encoded cursor', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => response(success));
    vi.stubGlobal('fetch', fetch);

    await expect(
      requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request()),
    ).resolves.toEqual({
      kind: 'success',
      response: success,
    });
    await requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request('next+&='));

    expect(fetch.mock.calls[0]?.[0]).toBe(
      'https://api.pinpop.example/api/v2/saved-place-map-pins?includeAddress=true',
    );
    expect(fetch.mock.calls[1]?.[0]).toBe(
      'https://api.pinpop.example/api/v2/saved-place-map-pins?cursor=next%2B%26%3D&includeAddress=true',
    );
    for (const [, init] of fetch.mock.calls) {
      expect(init?.method).toBe('GET');
      expect(init?.cache).toBe('no-store');
      expect(init?.credentials).toBe('omit');
      expect(init?.redirect).toBeUndefined();
      const headers = new Headers(init?.headers);
      expect(headers.get('Accept')).toBe('application/json, application/problem+json');
      expect(headers.get('Authorization')).toBe(`Bearer ${TOKEN}`);
      expect(headers.get('X-User-Id')).toBeNull();
      expect(headers.get('Content-Type')).toBeNull();
      expect(init?.body).toBeUndefined();
    }
  });

  it('preserves platform redirect behavior without feature-specific final URL rejection', async () => {
    const completed = response(success);
    Object.defineProperties(completed, {
      redirected: { value: true },
      url: { value: 'https://api.pinpop.example/transport-result' },
    });
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => completed),
    );
    await expect(
      requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request()),
    ).resolves.toEqual({
      kind: 'success',
      response: success,
    });
  });

  it('maps auth, typed endpoint problems and hostile response boundaries', async () => {
    const endpointProblem = {
      type: 'https://pinpop.example/problems/saved-place-map-preview',
      title: 'Saved place map preview failed',
      status: 503,
      code: 'PLACE_CARD_MAP_PREVIEW_TEMPORARILY_UNAVAILABLE',
      retryable: true,
    };
    const responses = [
      response({ code: 'AUTH_ACCESS_MISSING' }, 401, 'application/problem+json'),
      response(endpointProblem, 503, 'application/problem+json'),
      response(success, 200, 'text/plain'),
      new Response('{', { status: 200, headers: { 'Content-Type': 'application/json' } }),
      response({ ...endpointProblem, retryable: false }, 503, 'application/problem+json'),
    ];
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => responses.shift() as Response),
    );

    await expect(
      requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request()),
    ).resolves.toEqual({
      kind: 'failure',
      reason: 'INVALID_RESPONSE',
    });
    await expect(
      requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request()),
    ).resolves.toEqual({
      kind: 'failure',
      reason: 'HTTP',
    });
    for (let index = 0; index < 3; index += 1) {
      await expect(
        requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request()),
      ).resolves.toEqual({ kind: 'failure', reason: 'INVALID_RESPONSE' });
    }
  });

  it('keeps success and problem parsing inside the exact request deadline', async () => {
    vi.useFakeTimers();
    parseDeadlineProbe.advanceMs = SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS;
    const endpointProblem = {
      type: 'https://pinpop.example/problems/saved-place-map-preview',
      title: 'Saved place map preview failed',
      status: 503,
      code: 'PLACE_CARD_MAP_PREVIEW_TEMPORARILY_UNAVAILABLE',
      retryable: true,
    };
    const responses = [
      response(success),
      response(endpointProblem, 503, 'application/problem+json'),
    ];
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => responses.shift() as Response),
    );

    await expect(
      requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request()),
    ).resolves.toEqual({
      kind: 'failure',
      reason: 'DEADLINE',
    });
    await expect(
      requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request()),
    ).resolves.toEqual({
      kind: 'failure',
      reason: 'DEADLINE',
    });
  });

  it('settles fetch and body stalls at the exact request deadline even when abort is ignored', async () => {
    vi.useFakeTimers();
    vi.stubGlobal(
      'fetch',
      vi.fn(() => new Promise<Response>(() => undefined)),
    );

    const stalledFetch = requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request());
    await vi.advanceTimersByTimeAsync(SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS - 1);
    let fetchSettled = false;
    void stalledFetch.finally(() => {
      fetchSettled = true;
    });
    await vi.advanceTimersByTimeAsync(0);
    expect(fetchSettled).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    await expect(stalledFetch).resolves.toEqual({ kind: 'failure', reason: 'DEADLINE' });

    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(new ReadableStream<Uint8Array>({ start() {} }), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          }),
      ),
    );
    const stalledBody = requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request());
    await vi.advanceTimersByTimeAsync(SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS);
    await expect(stalledBody).resolves.toEqual({ kind: 'failure', reason: 'DEADLINE' });
  });

  it('keeps caller cancellation outside the visible query-state result', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(() => new Promise<Response>(() => undefined)),
    );
    const controller = new AbortController();
    const pending = requestSavedPlaceMapPreview(
      buildSavedPlaceMapPreviewV2Request(),
      controller.signal,
    );
    controller.abort();

    await expect(pending).rejects.toBeInstanceOf(SavedPlaceMapPreviewRequestAborted);
  });
});

describe('address-aware canonical Native transport', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
  });
  it.each([false, true])(
    'carries the exact address selector with user-confirmed mode %s',
    async (includeUserConfirmed) => {
      const fetch = vi.fn<typeof globalThis.fetch>(async () => response(success));
      vi.stubGlobal('fetch', fetch);
      for (const cursor of [null, 'ppmp2.synthetic+&='])
        await requestSavedPlaceMapPreview(
          buildSavedPlaceMapPreviewV2Request(cursor, includeUserConfirmed),
        );
      const suffix = includeUserConfirmed ? '&includeUserConfirmed=true' : '';
      expect(fetch.mock.calls.map(([url]) => url)).toEqual([
        `https://api.pinpop.example/api/v2/saved-place-map-pins?includeAddress=true${suffix}`,
        `https://api.pinpop.example/api/v2/saved-place-map-pins?cursor=ppmp2.synthetic%2B%26%3D&includeAddress=true${suffix}`,
      ]);
    },
  );

  it.each([
    '/api/v2/saved-place-map-pins',
    '/api/v2/saved-place-map-pins?includeAddress=false',
    '/api/v2/saved-place-map-pins?includeAddress=',
    '/api/v2/saved-place-map-pins?includeAddress=true&includeAddress=true',
    '/api/v2/saved-place-map-pins?includeAddress=true&includeUserConfirmed=false',
    '/api/v2/saved-place-map-pins?includeAddress=true&unknown=true',
    '/api/v2/saved-place-map-pins?cursor=next&includeAddress=true&includeAddress=true',
    '/api/v2/saved-place-map-pins?cursor=%ZZ&includeAddress=true',
    '/api/v2/saved-place-map-pins?cursor=next',
  ])('rejects a noncanonical v2 path before fetching: %s', async (path) => {
    const fetch = vi.fn<typeof globalThis.fetch>();
    vi.stubGlobal('fetch', fetch);
    await expect(
      requestSavedPlaceMapPreview({ ...buildSavedPlaceMapPreviewV2Request(), path }),
    ).resolves.toEqual({ kind: 'failure', reason: 'INVALID_RESPONSE' });
    expect(fetch).not.toHaveBeenCalled();
  });

  it.each(['legacy', 'missing', 'empty', 'unknown', 'nul'] as const)(
    'rejects %s response instead of accepting a partial address list',
    async (invalid) => {
      const entry: Record<string, unknown> = { ...item };
      let schemaVersion = success.schemaVersion as string;
      if (invalid === 'legacy') {
        schemaVersion = 'pinpop-saved-place-map-preview.v1';
        delete entry.displayAddress;
      } else if (invalid === 'missing') delete entry.displayAddress;
      else if (invalid === 'empty') entry.displayAddress = '  ';
      else if (invalid === 'unknown') entry.extra = true;
      else entry.displayAddress = '서울\u0000가상길';
      vi.stubGlobal(
        'fetch',
        vi.fn(async () => response({ ...success, schemaVersion, items: [entry] })),
      );
      await expect(
        requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewV2Request()),
      ).resolves.toEqual({ kind: 'failure', reason: 'INVALID_RESPONSE' });
    },
  );
});
