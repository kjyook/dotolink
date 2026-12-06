import { afterEach, describe, expect, it, vi } from 'vitest';
import { createSavedPlaceCardDetailR26Fixtures } from '@pinpop/shared/saved-place-card-detail-client';

import {
  requestSavedPlaceCardDetail,
  WebSavedPlaceCardDetailRequestAborted,
} from './saved-place-card-detail-request';

const cardId = '10000000-0000-4000-8000-000000000001';
const path = `/api/v2/saved-place-cards/${cardId}`;

function browserWindow() {
  return {
    location: { origin: 'https://pinpop.test' },
    setTimeout: globalThis.setTimeout,
    clearTimeout: globalThis.clearTimeout,
  };
}

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe('saved-place card detail Web request', () => {
  it('accepts v6 on the same GET and does not retry an old server unknown-selector 400', async () => {
    const fixture = createSavedPlaceCardDetailR26Fixtures().maximumKakao;
    vi.stubGlobal('window', browserWindow());
    const fetch = vi.fn<typeof globalThis.fetch>().mockResolvedValue(
      new Response(
        JSON.stringify({
          schemaVersion: 'pinpop-saved-place-card-detail.v6',
          detail: fixture.response,
          mapFirstEnrichment: null,
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ),
    );
    vi.stubGlobal('fetch', fetch);
    await expect(
      requestSavedPlaceCardDetail(
        `/api/v2/saved-place-cards/${fixture.response.card.id}`,
        fixture.response.card.id,
      ),
    ).resolves.toMatchObject({
      result: { kind: 'DETAIL_RESPONSE', response: { mapFirstDescriptionProjection: true } },
    });
    expect(fetch).toHaveBeenCalledTimes(1);
    fetch.mockClear();
    fetch.mockResolvedValue(
      new Response('{}', { status: 400, headers: { 'Content-Type': 'application/problem+json' } }),
    );
    await expect(requestSavedPlaceCardDetail(path, cardId)).resolves.toMatchObject({
      result: { kind: 'DETAIL_REQUEST_FAILURE' },
    });
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it('uses the exact relative credentialed GET and admits a strict response', async () => {
    const fixture = createSavedPlaceCardDetailR26Fixtures().maximumCaption;
    const fixtureCardId = fixture.response.card.id;
    const fixturePath = `/api/v2/saved-place-cards/${fixtureCardId}`;
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      new Response(fixture.bodyJson, {
        status: 200,
        headers: { 'Content-Type': 'application/json; charset=utf-8' },
      }),
    );
    vi.stubGlobal('window', browserWindow());
    vi.stubGlobal('fetch', fetchMock);

    await expect(requestSavedPlaceCardDetail(fixturePath, fixtureCardId)).resolves.toMatchObject({
      kind: 'detail',
      result: { kind: 'DETAIL_RESPONSE', response: { card: { id: fixtureCardId } } },
    });
    const [target, init] = fetchMock.mock.calls[0]!;
    expect(target).toBe(fixturePath);
    expect(init).toMatchObject({
      method: 'GET',
      cache: 'no-store',
      credentials: 'same-origin',
      redirect: 'error',
    });
    expect(init).not.toHaveProperty('body');
    expect(new Headers(init?.headers).get('Accept')).toBe(
      'application/json, application/problem+json',
    );
    expect(new Headers(init?.headers).get('X-PinPop-Enrichment-Projection')).toBe('map-first-v2');
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('keeps Auth problems distinct and derives the exact Retry-After boundary', async () => {
    vi.spyOn(Date, 'now').mockReturnValue(1_000);
    vi.stubGlobal('window', browserWindow());
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(
            JSON.stringify({
              type: 'https://pinpop.example/problems/auth',
              title: 'Authentication request failed',
              status: 429,
              code: 'AUTH_RATE_LIMITED',
              retryable: true,
            }),
            {
              status: 429,
              headers: {
                'Content-Type': 'application/problem+json',
                'Retry-After': '60',
              },
            },
          ),
      ),
    );
    await expect(requestSavedPlaceCardDetail(path, cardId)).resolves.toEqual({
      kind: 'auth',
      code: 'AUTH_RATE_LIMITED',
      retryNotBeforeEpochMs: 61_000,
    });
  });

  it('rejects mismatch, streamed max+1 and lifecycle abort without presentation', async () => {
    vi.stubGlobal('window', browserWindow());
    const mismatch = new Response('{}', {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    });
    Object.defineProperty(mismatch, 'url', { value: 'https://pinpop.test/api/v2/other' });
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => mismatch),
    );
    await expect(requestSavedPlaceCardDetail(path, cardId)).resolves.toMatchObject({
      kind: 'detail',
      result: { failure: { kind: 'INVALID_RESPONSE', retryable: false } },
    });

    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(new Uint8Array(262_145), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          }),
      ),
    );
    await expect(requestSavedPlaceCardDetail(path, cardId)).resolves.toMatchObject({
      result: { failure: { kind: 'INVALID_RESPONSE', retryable: false } },
    });

    const controller = new AbortController();
    controller.abort();
    await expect(
      requestSavedPlaceCardDetail(path, cardId, controller.signal),
    ).rejects.toBeInstanceOf(WebSavedPlaceCardDetailRequestAborted);
  });

  it('admits both exact streamed caps and rejects the next byte', async () => {
    vi.stubGlobal('window', browserWindow());
    const success = createSavedPlaceCardDetailR26Fixtures().maximumKakao;
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(success.bodyJson, {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          }),
      ),
    );
    await expect(
      requestSavedPlaceCardDetail(
        `/api/v2/saved-place-cards/${success.response.card.id}`,
        success.response.card.id,
      ),
    ).resolves.toMatchObject({ result: { kind: 'DETAIL_RESPONSE' } });

    const problem = JSON.stringify({
      type: 'https://pinpop.example/problems/saved-place-card-query',
      title: 'Saved place card query failed',
      status: 503,
      code: 'PLACE_CARD_TEMPORARILY_UNAVAILABLE',
      retryable: true,
    });
    const exactProblem = `${problem}${' '.repeat(8_192 - new TextEncoder().encode(problem).length)}`;
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(exactProblem, {
            status: 503,
            headers: { 'Content-Type': 'application/problem+json' },
          }),
      ),
    );
    await expect(requestSavedPlaceCardDetail(path, cardId)).resolves.toMatchObject({
      result: { failure: { kind: 'HTTP', status: 503, retryable: true } },
    });
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(`${exactProblem} `, {
            status: 503,
            headers: { 'Content-Type': 'application/problem+json' },
          }),
      ),
    );
    await expect(requestSavedPlaceCardDetail(path, cardId)).resolves.toMatchObject({
      result: { failure: { kind: 'INVALID_RESPONSE', retryable: false } },
    });
  });

  it.each([
    ['application/json, text/plain'],
    ['application/json; charset=utf-8; charset=utf-8'],
    ['application/json; charset=iso-8859-1'],
    ['application/problem+json'],
    ['text/plain'],
  ])('rejects malformed or mismatched success media %s', async (contentType) => {
    vi.stubGlobal('window', browserWindow());
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () => new Response('{}', { status: 200, headers: { 'Content-Type': contentType } }),
      ),
    );
    await expect(requestSavedPlaceCardDetail(path, cardId)).resolves.toMatchObject({
      result: { failure: { kind: 'INVALID_RESPONSE', retryable: false } },
    });
  });

  it('rejects a strictly parsed response-card mismatch before presentation', async () => {
    vi.stubGlobal('window', browserWindow());
    const raw = JSON.parse(createSavedPlaceCardDetailR26Fixtures().maximumCaption.bodyJson);
    raw.card.id = '10000000-0000-4000-8000-000000000002';
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(JSON.stringify(raw), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          }),
      ),
    );
    await expect(requestSavedPlaceCardDetail(path, cardId)).resolves.toMatchObject({
      result: { failure: { kind: 'INVALID_RESPONSE', retryable: false } },
    });
  });

  it('maps network, body interruption and the exact deadline while silencing a late external abort', async () => {
    vi.stubGlobal('window', browserWindow());
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        throw new TypeError('offline');
      }),
    );
    await expect(requestSavedPlaceCardDetail(path, cardId)).resolves.toMatchObject({
      result: { failure: { kind: 'TRANSPORT', retryable: true } },
    });

    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(
            new ReadableStream({
              start(controller) {
                controller.enqueue(new Uint8Array([123]));
                controller.error(new Error('interrupted'));
              },
            }),
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          ),
      ),
    );
    await expect(requestSavedPlaceCardDetail(path, cardId)).resolves.toMatchObject({
      result: { failure: { kind: 'TRANSPORT', retryable: true } },
    });

    const deferred = Promise.withResolvers<Response>();
    const lifecycle = new AbortController();
    vi.stubGlobal(
      'fetch',
      vi.fn(() => deferred.promise),
    );
    const pending = requestSavedPlaceCardDetail(path, cardId, lifecycle.signal);
    deferred.resolve(
      new Response('{}', { status: 200, headers: { 'Content-Type': 'application/json' } }),
    );
    lifecycle.abort();
    await expect(pending).rejects.toBeInstanceOf(WebSavedPlaceCardDetailRequestAborted);

    vi.useFakeTimers();
    vi.stubGlobal('window', browserWindow());
    vi.stubGlobal(
      'fetch',
      vi.fn(
        (_target, init) =>
          new Promise<Response>((_resolve, reject) => {
            init?.signal?.addEventListener('abort', () =>
              reject(new DOMException('aborted', 'AbortError')),
            );
          }),
      ),
    );
    const timed = requestSavedPlaceCardDetail(path, cardId);
    await vi.advanceTimersByTimeAsync(8_000);
    await expect(timed).resolves.toMatchObject({
      result: { failure: { kind: 'TRANSPORT', retryable: true } },
    });
  });
});

it('uses the v3 route and validates its actual resolved URL when quality is enabled', async () => {
  vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'true');
  vi.stubGlobal('window', browserWindow());
  const detail = createSavedPlaceCardDetailR26Fixtures().maximumCaption.response;
  const target = `/api/v2/saved-place-card-details/${detail.card.id}`;
  const wire = {
    schemaVersion: 'pinpop-saved-place-card-detail.v3',
    origin: 'KAKAO_VERIFIED',
    detail,
    sourceInformation: null,
  };
  const response = new Response(JSON.stringify(wire), {
    headers: { 'Content-Type': 'application/json' },
  });
  Object.defineProperty(response, 'url', { value: 'https://pinpop.test' + target });
  const request = vi.fn<typeof fetch>().mockResolvedValue(response);
  vi.stubGlobal('fetch', request);
  expect(
    await requestSavedPlaceCardDetail(
      `/api/v2/saved-place-cards/${detail.card.id}`,
      detail.card.id,
    ),
  ).toMatchObject({ kind: 'detail', result: { kind: 'DETAIL_RESPONSE', response: wire } });
  expect(request.mock.calls[0]![0]).toBe(target);
  expect(new Headers(request.mock.calls[0]![1]?.headers).has('X-PinPop-Place-Contract')).toBe(
    false,
  );
});

describe('Naver Web TikTok detail projection', () => {
  it.each(['naver-direct-v1', 'naver-direct-v2'] as const)(
    'combines %s with the source selector and keeps the decoders exact',
    async (selector) => {
      vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_PROFILE', 'NAVER_V1');
      vi.resetModules();
      const { requestSavedPlaceCardDetail } = await import('./saved-place-card-detail-request');
      const { neutralDetailFixture } =
        await import('../../../../../packages/shared/src/saved-place-card-detail-client/neutral-detail.test-fixtures');
      vi.stubGlobal('window', browserWindow());
      const legacy = neutralDetailFixture();
      const id = legacy.detail.card.id;
      const url = 'https://www.tiktok.com/@pinpop/photo/12345';
      const detail = {
        ...legacy,
        schemaVersion: 'saved-place-detail.tiktok.v1',
        detail: {
          ...legacy.detail,
          sources: {
            count: 1,
            hasMore: false,
            items: [
              {
                id: '70000000-0000-4000-8000-000000000002',
                platform: 'TIKTOK',
                contentType: 'PHOTO',
                previewUrl: null,
                comparison: null,
                url,
              },
            ],
          },
        },
      };
      const read = () =>
        requestSavedPlaceCardDetail('/api/v2/saved-place-cards/' + id, id, undefined, selector);
      const version = selector === 'naver-direct-v2' ? 'v2' : 'v1';
      const wrapper = {
        schemaVersion: 'saved-place-detail-enriched.tiktok.' + version,
        detail,
        enrichment: null,
        freshness: null,
      };
      const respond = (value: unknown, echo?: string) =>
        new Response(JSON.stringify(value), {
          headers: {
            'Content-Type': 'application/json',
            'Cache-Control': 'private, no-store, max-age=0',
            ...(echo ? { 'X-PinPop-Source-Contract': echo } : {}),
          },
        });
      const fetchMock = vi
        .fn<typeof globalThis.fetch>()
        .mockResolvedValueOnce(respond(wrapper, 'tiktok-v1'))
        .mockResolvedValueOnce(respond(wrapper))
        .mockResolvedValueOnce(respond({ ...wrapper, detail: legacy }, 'tiktok-v1'))
        .mockResolvedValueOnce(
          respond({
            ...wrapper,
            detail: legacy,
            schemaVersion:
              selector === 'naver-direct-v2'
                ? 'saved-place-detail.neutral.v4'
                : 'saved-place-detail.neutral.v3',
          }),
        );
      vi.stubGlobal('fetch', fetchMock);
      await expect(read()).resolves.toMatchObject({ kind: 'tiktok-detail', detail });
      const target = fetchMock.mock.calls[0];
      expect(target?.[0]).toBe('/api/v2/saved-place-card-details/' + id);
      expect(new Headers(target?.[1]?.headers).get('X-PinPop-Source-Contract')).toBe('tiktok-v1');
      expect(new Headers(target?.[1]?.headers).get('X-PinPop-Enrichment-Projection')).toBe(
        selector,
      );
      await expect(read()).resolves.toMatchObject({
        kind: 'detail',
        result: { kind: 'DETAIL_REQUEST_FAILURE' },
      });
      await expect(read()).resolves.toMatchObject({
        kind: 'detail',
        result: { kind: 'DETAIL_REQUEST_FAILURE' },
      });
      await expect(read()).resolves.toMatchObject({
        kind: 'detail',
        result: { kind: 'DETAIL_RESPONSE', response: legacy },
      });
    },
  );

  it('keeps directly registered cards readable after an exact negotiated 404', async () => {
    vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_PROFILE', 'NAVER_V1');
    vi.resetModules();
    const { requestSavedPlaceCardDetail } = await import('./saved-place-card-detail-request');
    const { personalDetailFixture, neutralDetailFixture } =
      await import('../../../../../packages/shared/src/saved-place-card-detail-client/neutral-detail.test-fixtures');
    const personal = personalDetailFixture();
    const id = personal.detail.card.id;
    const problem = () =>
      new Response(
        JSON.stringify({
          type: 'https://pinpop.example/problems/saved-place-card-query',
          title: 'Saved place card query failed',
          status: 404,
          code: 'PLACE_CARD_NOT_FOUND',
          retryable: false,
        }),
        { status: 404, headers: { 'Content-Type': 'application/problem+json' } },
      );
    const success = (value: unknown) =>
      new Response(JSON.stringify(value), {
        headers: {
          'Content-Type': 'application/json',
          'Cache-Control': 'private, no-store, max-age=0',
        },
      });
    vi.stubGlobal('window', browserWindow());
    const fetchMock = vi
      .fn<typeof globalThis.fetch>()
      .mockResolvedValueOnce(problem())
      .mockResolvedValueOnce(success(personal))
      .mockResolvedValueOnce(problem())
      .mockResolvedValueOnce(success(neutralDetailFixture()));
    vi.stubGlobal('fetch', fetchMock);
    const read = () => requestSavedPlaceCardDetail('/api/v2/saved-place-cards/' + id, id);
    await expect(read()).resolves.toMatchObject({
      kind: 'detail',
      result: { kind: 'DETAIL_RESPONSE', response: personal },
    });
    expect(fetchMock.mock.calls[0]?.[0]).toBe(fetchMock.mock.calls[1]?.[0]);
    expect(new Headers(fetchMock.mock.calls[0]?.[1]?.headers).get('X-PinPop-Source-Contract')).toBe(
      'tiktok-v1',
    );
    expect(
      new Headers(fetchMock.mock.calls[1]?.[1]?.headers).get('X-PinPop-Source-Contract'),
    ).toBeNull();
    await expect(read()).resolves.toMatchObject({
      kind: 'detail',
      result: { kind: 'DETAIL_REQUEST_FAILURE', failure: { status: 404 } },
    });
  });
});
