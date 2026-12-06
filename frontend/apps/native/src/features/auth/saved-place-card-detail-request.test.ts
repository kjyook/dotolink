import { readFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  AUTH_PROBLEM_RETRYABLE,
  AUTH_PROBLEM_STATUS,
  type AuthProblemCode,
} from '@pinpop/shared/auth';
import {
  SAVED_PLACE_CARD_QUERY_PROBLEM_RETRYABLE,
  SAVED_PLACE_CARD_QUERY_PROBLEM_STATUS,
  SAVED_PLACE_CARD_QUERY_PROBLEM_TITLE,
  SAVED_PLACE_CARD_QUERY_PROBLEM_TYPE,
} from '@pinpop/shared/saved-place-card-query';
import {
  SAVED_PLACE_CARD_DETAIL_REQUEST_DEADLINE_MS,
  createSavedPlaceCardDetailR26Fixtures,
} from '@pinpop/shared/saved-place-card-detail-client';

import {
  AuthenticatedNativeSavedPlaceCardDetailRequester,
  NativeSavedPlaceCardDetailRequestAborted,
} from './saved-place-card-detail-request';
import { mapOnlyDetailTestFixture } from '../saved-place-card-detail/map-first-detail-test-fixture';

const ORIGIN = 'https://api.pinpop.test';
const CARD_ID = '10000000-0000-4000-8000-000000000149';
const ACCESS = `pp_at_v1.${'A'.repeat(43)}`;
const READY_JSON = readFileSync(
  new URL(
    '../../../../../packages/shared/src/saved-place-card-query/fixtures/detail-v2-ready.json',
    import.meta.url,
  ),
  'utf8',
);

function response(
  body: string,
  status: number,
  contentType: string,
  headers: Readonly<Record<string, string>> = {},
): Response {
  return new Response(body, {
    status,
    headers: { 'Content-Type': contentType, ...headers },
  });
}

function requester(fetch: typeof globalThis.fetch) {
  return new AuthenticatedNativeSavedPlaceCardDetailRequester({ apiOrigin: ORIGIN, fetch });
}

function arrayBufferResponse(
  bytes: Uint8Array,
  status = 200,
  contentType = 'application/json',
  read: () => Promise<ArrayBuffer> = async () =>
    bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer,
): Response {
  return {
    arrayBuffer: read,
    body: undefined,
    headers: {
      get: (name: string) => (name.toLowerCase() === 'content-type' ? contentType : null),
    },
    redirected: false,
    status,
    url: '',
  } as unknown as Response;
}

function responseWithUnrepresentableContentType(value: string): Response {
  const result = response(READY_JSON, 200, 'application/json');
  Object.defineProperty(result, 'headers', {
    value: {
      get: (name: string) => (name.toLowerCase() === 'content-type' ? value : null),
    },
  });
  return result;
}

function authProblem(code: AuthProblemCode) {
  const status = AUTH_PROBLEM_STATUS[code];
  if (status === null) throw new Error('callback-only');
  return {
    type: 'https://pinpop.example/problems/auth',
    title: 'Authentication request failed',
    status,
    code,
    retryable: AUTH_PROBLEM_RETRYABLE[code],
  };
}

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllEnvs();
});

describe('AuthenticatedNativeSavedPlaceCardDetailRequester', () => {
  it('accepts v6 from the same GET and never retries an unknown-selector 400', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => response(JSON.stringify({
      schemaVersion: 'pinpop-saved-place-card-detail.v6', detail: JSON.parse(READY_JSON), mapFirstEnrichment: null,
    }), 200, 'application/json'));
    const client = requester(fetch as typeof globalThis.fetch);
    await expect(client.request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID))
      .resolves.toMatchObject({ result: { kind: 'DETAIL_RESPONSE', response: { mapFirstDescriptionProjection: true } } });
    expect(fetch).toHaveBeenCalledTimes(1);
    fetch.mockClear(); fetch.mockImplementation(async () => response('{}', 400, 'application/problem+json'));
    await expect(client.request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID))
      .resolves.toMatchObject({ result: { kind: 'DETAIL_REQUEST_FAILURE' } });
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it('opts into canonical map-aware v5 and the map-first header independently of the old quality flag', async () => {
    vi.stubEnv('EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED', '1');
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'false');
    const fixture = mapOnlyDetailTestFixture(),
      card = fixture.detail.card.id;
    const fetch = vi.fn<typeof globalThis.fetch>(async () =>
      response(
        JSON.stringify({
          ...fixture,
          schemaVersion: 'pinpop-saved-place-card-detail.v5',
          detail: {
            ...fixture.detail,
            schemaVersion: 'pinpop-saved-place-card-detail-map-aware.v1',
          },
        }),
        200,
        'application/json',
      ),
    );
    const result = await requester(fetch as typeof globalThis.fetch).request(
      ACCESS,
      `/api/v2/saved-place-cards/${card}`,
      card,
    );
    expect(result).toMatchObject({
      kind: 'detail',
      result: { kind: 'DETAIL_RESPONSE', response: { detail: { card: { id: card } } } },
    });
    expect(fetch.mock.calls[0]![0]).toBe(
      `${ORIGIN}/api/v2/saved-place-card-details/${card}?includeMapSaved=true`,
    );
    expect(
      new Headers(fetch.mock.calls[0]![1]?.headers).get('X-PinPop-Enrichment-Projection'),
    ).toBe('map-first-v2');
  });
  it('uses the exact credentialed Native GET and returns the strictly parsed identity', async () => {
    const fetch = vi.fn(async (_input: RequestInfo | URL, _init?: RequestInit) =>
      response(READY_JSON, 200, 'application/json; charset=utf-8'),
    );
    await expect(
      requester(fetch as typeof globalThis.fetch).request(
        ACCESS,
        `/api/v2/saved-place-cards/${CARD_ID}`,
        CARD_ID,
      ),
    ).resolves.toMatchObject({
      kind: 'detail',
      result: { kind: 'DETAIL_RESPONSE', response: { card: { id: CARD_ID } } },
    });
    expect(fetch).toHaveBeenCalledWith(
      `${ORIGIN}/api/v2/saved-place-cards/${CARD_ID}`,
      expect.objectContaining({
        cache: 'no-store',
        credentials: 'omit',
        headers: {
          Accept: 'application/json, application/problem+json',
          Authorization: `Bearer ${ACCESS}`,
          'X-PinPop-Enrichment-Projection': 'map-first-v2',
        },
        method: 'GET',
        redirect: 'error',
      }),
    );
    expect(fetch.mock.calls[0]![1]!.headers).not.toHaveProperty('Cache-Control');
    expect(fetch.mock.calls[0]![1]).not.toHaveProperty('body');
    expect(JSON.stringify(fetch.mock.calls[0]![1])).not.toMatch(/Cookie|ownerId/);
  });

  it('keeps the bounded fallback fail-closed when a platform response has no body stream', async () => {
    const readyBytes = new TextEncoder().encode(READY_JSON);
    await expect(
      requester(
        vi.fn(async () => arrayBufferResponse(readyBytes)) as typeof globalThis.fetch,
      ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID),
    ).resolves.toMatchObject({ result: { kind: 'DETAIL_RESPONSE' } });

    await expect(
      requester(
        vi.fn(async () => arrayBufferResponse(new Uint8Array(262_145))) as typeof globalThis.fetch,
      ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID),
    ).resolves.toMatchObject({
      result: { failure: { kind: 'INVALID_RESPONSE', retryable: false } },
    });

    let release!: () => void;
    const pendingRead = new Promise<ArrayBuffer>((resolve) => {
      release = () => resolve(readyBytes.buffer as ArrayBuffer);
    });
    const lifecycle = new AbortController();
    const pending = requester(
      vi.fn(async () =>
        arrayBufferResponse(readyBytes, 200, 'application/json', () => pendingRead),
      ) as typeof globalThis.fetch,
    ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID, lifecycle.signal);
    lifecycle.abort();
    release();
    await expect(pending).rejects.toBeInstanceOf(NativeSavedPlaceCardDetailRequestAborted);
  });

  it('rejects a path/query mismatch against the canonical card target before fetch', async () => {
    const fetch = vi.fn();
    await expect(
      requester(fetch as typeof globalThis.fetch).request(
        ACCESS,
        `${`/api/v2/saved-place-cards/${CARD_ID}`}?unexpected=1`,
        CARD_ID,
      ),
    ).resolves.toEqual({
      kind: 'detail',
      result: {
        kind: 'DETAIL_REQUEST_FAILURE',
        failure: { kind: 'INVALID_RESPONSE', retryable: false },
      },
    });
    expect(fetch).not.toHaveBeenCalled();
  });

  it.each([
    ['wrong media', response(READY_JSON, 200, 'text/plain')],
    ['invalid status', response('{}', 302, 'application/problem+json')],
    ['malformed length', response(READY_JSON, 200, 'application/json', { 'Content-Length': '-1' })],
    [
      'oversize length',
      response(READY_JSON, 200, 'application/json', { 'Content-Length': '2097153' }),
    ],
    [
      'confusable charset',
      responseWithUnrepresentableContentType('application/json; charſet=utf-8'),
    ],
    [
      'duplicate parameters',
      response(READY_JSON, 200, 'application/json; charset=utf-8; charset=utf-8'),
    ],
  ])('rejects %s before presentation', async (_label, invalidResponse) => {
    await expect(
      requester(vi.fn(async () => invalidResponse) as typeof globalThis.fetch).request(
        ACCESS,
        `/api/v2/saved-place-cards/${CARD_ID}`,
        CARD_ID,
      ),
    ).resolves.toEqual({
      kind: 'detail',
      result: {
        kind: 'DETAIL_REQUEST_FAILURE',
        failure: { kind: 'INVALID_RESPONSE', retryable: false },
      },
    });
  });

  it.each([
    ['success with problem media', READY_JSON, 200, 'application/problem+json'],
    ['problem with success media', '{}', 404, 'application/json'],
    ['missing media', READY_JSON, 200, ''],
    ['comma media list', READY_JSON, 200, 'application/json, text/plain'],
    ['unsupported media parameter', READY_JSON, 200, 'application/json; profile="x"'],
  ])('rejects the %s status/media pair', async (_label, body, status, contentType) => {
    const invalid = response(body, status, contentType || 'application/json');
    if (contentType === '') {
      Object.defineProperty(invalid, 'headers', {
        value: { get: () => null },
      });
    }
    await expect(
      requester(vi.fn(async () => invalid) as typeof globalThis.fetch).request(
        ACCESS,
        `/api/v2/saved-place-cards/${CARD_ID}`,
        CARD_ID,
      ),
    ).resolves.toMatchObject({
      result: { failure: { kind: 'INVALID_RESPONSE', retryable: false } },
    });
  });

  it('rejects redirect/final URL drift and a mismatching parsed card before presentation', async () => {
    for (const [redirected, url] of [
      [true, `${ORIGIN}/api/v2/saved-place-cards/${CARD_ID}`],
      [false, `${ORIGIN}/other`],
    ] as const) {
      const invalid = response(READY_JSON, 200, 'application/json');
      Object.defineProperties(invalid, {
        redirected: { value: redirected },
        url: { value: url },
      });
      const drift = await requester(vi.fn(async () => invalid) as typeof globalThis.fetch).request(
        ACCESS,
        `/api/v2/saved-place-cards/${CARD_ID}`,
        CARD_ID,
      );
      expect(drift).toMatchObject({ result: { failure: { kind: 'INVALID_RESPONSE' } } });
    }

    const mismatch = await requester(
      vi.fn(async () => response(READY_JSON, 200, 'application/json')) as typeof globalThis.fetch,
    ).request(
      ACCESS,
      '/api/v2/saved-place-cards/20000000-0000-4000-8000-000000000149',
      '20000000-0000-4000-8000-000000000149',
    );
    expect(mismatch).toEqual({
      kind: 'detail',
      result: {
        kind: 'DETAIL_REQUEST_FAILURE',
        failure: { kind: 'INVALID_RESPONSE', retryable: false },
      },
    });
  });

  it('maps the pinned Expo redirect rejection to non-retryable invalid response', async () => {
    await expect(
      requester(
        vi.fn(async () =>
          Promise.reject(
            new Error("fetch failed: Redirect is not allowed when redirect mode is 'error'"),
          ),
        ) as typeof globalThis.fetch,
      ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID),
    ).resolves.toEqual({
      kind: 'detail',
      result: {
        kind: 'DETAIL_REQUEST_FAILURE',
        failure: { kind: 'INVALID_RESPONSE', retryable: false },
      },
    });

    await expect(
      requester(
        vi.fn(async () =>
          Promise.reject(
            new Error("fetch failed: Redirect is not allowed when redirect mode is 'error' "),
          ),
        ) as typeof globalThis.fetch,
      ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID),
    ).resolves.toMatchObject({
      result: { failure: { kind: 'TRANSPORT', retryable: true } },
    });
  });

  it('accepts the exact success cap and rejects its next streamed byte', async () => {
    const maximum = createSavedPlaceCardDetailR26Fixtures().maximumKakao;
    expect(maximum.bodyUtf8Bytes).toBe(262_144);
    const exact = await requester(
      vi.fn(async () =>
        response(maximum.bodyJson, 200, 'application/json'),
      ) as typeof globalThis.fetch,
    ).request(
      ACCESS,
      `/api/v2/saved-place-cards/${maximum.response.card.id}`,
      maximum.response.card.id,
    );
    expect(exact).toMatchObject({ result: { kind: 'DETAIL_RESPONSE' } });

    const nextByte = await requester(
      vi.fn(async () =>
        response(`${maximum.bodyJson} `, 200, 'application/json'),
      ) as typeof globalThis.fetch,
    ).request(
      ACCESS,
      `/api/v2/saved-place-cards/${maximum.response.card.id}`,
      maximum.response.card.id,
    );
    expect(nextByte).toMatchObject({ result: { failure: { kind: 'INVALID_RESPONSE' } } });
  });

  it('keeps streamed oversize non-retryable even when reader cancellation rejects', async () => {
    let requestSignal: AbortSignal | undefined;
    const cancel = vi.fn(async () => {
      throw new Error('cancel failed');
    });
    const oversized = {
      body: {
        getReader: () => ({
          cancel,
          read: vi.fn(async () => ({
            done: false,
            value: new Uint8Array(262_145),
          })),
        }),
      },
      headers: {
        get: (name: string) => (name.toLowerCase() === 'content-type' ? 'application/json' : null),
      },
      redirected: false,
      status: 200,
      url: '',
    } as unknown as Response;
    const fetchMock = vi.fn(async (_target: string, init?: RequestInit) => {
      requestSignal = init?.signal ?? undefined;
      return oversized;
    }) as typeof globalThis.fetch;
    await expect(
      requester(fetchMock).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID),
    ).resolves.toMatchObject({
      result: { failure: { kind: 'INVALID_RESPONSE', retryable: false } },
    });
    expect(cancel).toHaveBeenCalledOnce();
    expect(requestSignal?.aborted).toBe(true);
  });

  it('keeps saved-place and Auth problem namespaces separate', async () => {
    const query = {
      type: SAVED_PLACE_CARD_QUERY_PROBLEM_TYPE,
      title: SAVED_PLACE_CARD_QUERY_PROBLEM_TITLE,
      status: SAVED_PLACE_CARD_QUERY_PROBLEM_STATUS.PLACE_CARD_NOT_FOUND,
      code: 'PLACE_CARD_NOT_FOUND',
      retryable: SAVED_PLACE_CARD_QUERY_PROBLEM_RETRYABLE.PLACE_CARD_NOT_FOUND,
    };
    await expect(
      requester(
        vi.fn(async () =>
          response(JSON.stringify(query), 404, 'application/problem+json'),
        ) as typeof globalThis.fetch,
      ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID),
    ).resolves.toEqual({
      kind: 'detail',
      result: {
        kind: 'DETAIL_REQUEST_FAILURE',
        failure: { kind: 'HTTP', status: 404, retryable: false },
      },
    });

    const auth = authProblem('AUTH_RATE_LIMITED');
    await expect(
      requester(
        vi.fn(async () =>
          response(JSON.stringify(auth), 429, 'application/problem+json', { 'Retry-After': '60' }),
        ) as typeof globalThis.fetch,
      ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID),
    ).resolves.toMatchObject({
      kind: 'auth-problem',
      problem: { code: 'AUTH_RATE_LIMITED' },
      retryAfterSeconds: 60,
    });
  });

  it('accepts the exact problem cap and rejects its next streamed byte', async () => {
    const query = {
      type: SAVED_PLACE_CARD_QUERY_PROBLEM_TYPE,
      title: SAVED_PLACE_CARD_QUERY_PROBLEM_TITLE,
      status: SAVED_PLACE_CARD_QUERY_PROBLEM_STATUS.PLACE_CARD_NOT_FOUND,
      code: 'PLACE_CARD_NOT_FOUND',
      retryable: SAVED_PLACE_CARD_QUERY_PROBLEM_RETRYABLE.PLACE_CARD_NOT_FOUND,
    };
    const compact = JSON.stringify(query);
    const exactBody = compact.padEnd(8_192, ' ');
    const exact = await requester(
      vi.fn(async () =>
        response(exactBody, 404, 'application/problem+json'),
      ) as typeof globalThis.fetch,
    ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID);
    expect(exact).toMatchObject({ result: { failure: { kind: 'HTTP', status: 404 } } });

    const nextByte = await requester(
      vi.fn(async () =>
        response(`${exactBody} `, 404, 'application/problem+json'),
      ) as typeof globalThis.fetch,
    ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID);
    expect(nextByte).toMatchObject({ result: { failure: { kind: 'INVALID_RESPONSE' } } });
  });

  it('classifies an interrupted body stream as retryable transport', async () => {
    const interrupted = new Response(
      new ReadableStream<Uint8Array>({
        pull(controller) {
          controller.error(new Error('stream interrupted'));
        },
      }),
      { status: 200, headers: { 'Content-Type': 'application/json' } },
    );
    await expect(
      requester(vi.fn(async () => interrupted) as typeof globalThis.fetch).request(
        ACCESS,
        `/api/v2/saved-place-cards/${CARD_ID}`,
        CARD_ID,
      ),
    ).resolves.toMatchObject({
      result: { failure: { kind: 'TRANSPORT', retryable: true } },
    });
  });

  it('maps deadline/network/body interruption and keeps lifecycle abort silent', async () => {
    vi.useFakeTimers();
    const pending = vi.fn(
      (_input, init) =>
        new Promise<Response>((_resolve, reject) => {
          init?.signal?.addEventListener('abort', () => reject(new Error('aborted')));
        }),
    );
    const deadline = requester(pending as typeof globalThis.fetch).request(
      ACCESS,
      `/api/v2/saved-place-cards/${CARD_ID}`,
      CARD_ID,
    );
    await vi.advanceTimersByTimeAsync(SAVED_PLACE_CARD_DETAIL_REQUEST_DEADLINE_MS);
    await expect(deadline).resolves.toMatchObject({
      result: { failure: { kind: 'TRANSPORT', retryable: true } },
    });

    const lifecycle = new AbortController();
    lifecycle.abort();
    await expect(
      requester(pending as typeof globalThis.fetch).request(
        ACCESS,
        `/api/v2/saved-place-cards/${CARD_ID}`,
        CARD_ID,
        lifecycle.signal,
      ),
    ).rejects.toBeInstanceOf(NativeSavedPlaceCardDetailRequestAborted);
  });

  it('keeps aborts silent after fetch resolution and while a body read is pending', async () => {
    let resolveFetch!: (value: Response) => void;
    const fetchAbort = new AbortController();
    const afterFetch = requester(
      vi.fn(
        () => new Promise<Response>((resolve) => (resolveFetch = resolve)),
      ) as typeof globalThis.fetch,
    ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID, fetchAbort.signal);
    resolveFetch(response(READY_JSON, 200, 'application/json'));
    fetchAbort.abort();
    await expect(afterFetch).rejects.toBeInstanceOf(NativeSavedPlaceCardDetailRequestAborted);

    let resolveRead!: (value: ReadableStreamReadResult<Uint8Array>) => void;
    const read = vi.fn(
      () => new Promise<ReadableStreamReadResult<Uint8Array>>((resolve) => (resolveRead = resolve)),
    );
    const bodyResponse = {
      body: { getReader: () => ({ cancel: vi.fn(), read }) },
      headers: {
        get: (name: string) => (name.toLowerCase() === 'content-type' ? 'application/json' : null),
      },
      redirected: false,
      status: 200,
      url: '',
    } as unknown as Response;
    const bodyAbort = new AbortController();
    const duringBody = requester(
      vi.fn(async () => bodyResponse) as typeof globalThis.fetch,
    ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID, bodyAbort.signal);
    await vi.waitFor(() => expect(read).toHaveBeenCalledOnce());
    bodyAbort.abort();
    resolveRead({ done: true, value: undefined });
    await expect(duringBody).rejects.toBeInstanceOf(NativeSavedPlaceCardDetailRequestAborted);
  });

  it('maps fetch rejection to transport and malformed JSON or strict DTO failure to invalid response', async () => {
    await expect(
      requester(
        vi.fn(async () => Promise.reject(new Error('offline'))) as typeof globalThis.fetch,
      ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID),
    ).resolves.toMatchObject({
      result: { failure: { kind: 'TRANSPORT', retryable: true } },
    });
    for (const body of ['{', '{}']) {
      await expect(
        requester(
          vi.fn(async () => response(body, 200, 'application/json')) as typeof globalThis.fetch,
        ).request(ACCESS, `/api/v2/saved-place-cards/${CARD_ID}`, CARD_ID),
      ).resolves.toMatchObject({
        result: { failure: { kind: 'INVALID_RESPONSE', retryable: false } },
      });
    }
  });
});

it('uses the authenticated v3 route while preserving the logical detail request fence', async () => {
  vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED', 'true');
  try {
    const detail = JSON.parse(READY_JSON);
    const target = `${ORIGIN}/api/v2/saved-place-card-details/${detail.card.id}`;
    const wire = {
      schemaVersion: 'pinpop-saved-place-card-detail.v3',
      origin: 'KAKAO_VERIFIED',
      detail,
      sourceInformation: null,
    };
    const resolved = response(JSON.stringify(wire), 200, 'application/json');
    Object.defineProperty(resolved, 'url', { value: target });
    const request = vi.fn<typeof fetch>().mockResolvedValue(resolved);
    expect(
      await requester(request as typeof globalThis.fetch).request(
        ACCESS,
        `/api/v2/saved-place-cards/${detail.card.id}`,
        detail.card.id,
      ),
    ).toMatchObject({ kind: 'detail', result: { kind: 'DETAIL_RESPONSE', response: wire } });
    expect(request.mock.calls[0]![0]).toBe(target);
  } finally {
    vi.unstubAllEnvs();
  }
});

describe('Native TikTok detail compatibility', () => {
  it('uses legacy details without an echoed contract and keeps mixed TikTok provenance with an exact echo', async () => {
    const {neutralDetailFixture} = await import('../../../../../packages/shared/src/saved-place-card-detail-client/neutral-detail.test-fixtures');
    const {projectNativeSocialDetail} = await import('../saved-place-card-detail/native-detail-presentation');
    const old = neutralDetailFixture();
    const cardId = old.detail.card.id;
    const path = '/api/v2/saved-place-cards/' + cardId;
    const original = 'https://www.tiktok.com/@pinpop/video/1234';
    const preview = 'https://p16-common-sign.tiktokcdn.com/place.jpeg';
    const tiktok = {...old, schemaVersion: 'saved-place-detail.tiktok.v1', detail: {...old.detail,
      sources: {count: 2, hasMore: false, items: [
        {id: '70000000-0000-4000-8000-000000000002', platform: 'TIKTOK',
          url: original, previewUrl: preview, contentType: 'PHOTO', comparison: null},
        ...old.detail.sources.items,
      ]},
    }};
    const fetch = vi.fn<typeof globalThis.fetch>()
      .mockResolvedValueOnce(response(JSON.stringify(old), 200, 'application/json'))
      .mockResolvedValueOnce(response(JSON.stringify(tiktok), 200, 'application/json', {'X-PinPop-Source-Contract': 'tiktok-v1'}))
      .mockResolvedValueOnce(response(JSON.stringify(tiktok), 200, 'application/json'));
    const client = new AuthenticatedNativeSavedPlaceCardDetailRequester({apiOrigin: ORIGIN, fetch: fetch as typeof globalThis.fetch, placeProfile: 'NAVER_V1'});
    await expect(client.request(ACCESS, path, cardId)).resolves.toMatchObject({kind: 'detail', result: {kind: 'DETAIL_RESPONSE'}});
    const next = await client.request(ACCESS, path, cardId);
    expect(next).toMatchObject({kind: 'tiktok-detail'});
    if (next.kind !== 'tiktok-detail') throw new Error('Expected TikTok detail');
    expect(next.detail.detail.sources.items.map(source => source.platform)).toEqual(['TIKTOK', 'PINPOP_MAP']);
    const projected = projectNativeSocialDetail(next.detail, false);
    expect(projected.hero.media).toMatchObject({kind: 'REMOTE', url: preview});
    expect(projected.representativeSourceAction).toMatchObject({url: original, label: 'TikTok 원본 게시물 열기'});
    await expect(client.request(ACCESS, path, cardId)).resolves.toMatchObject({kind: 'detail', result: {kind: 'DETAIL_REQUEST_FAILURE'}});
    for (const [, init] of fetch.mock.calls) expect(new Headers(init?.headers).get('X-PinPop-Source-Contract')).toBe('tiktok-v1');
  });
});

it('opens the canonical video from a mixed detail while admission is off and retains its primary thumbnail', async () => {
  const {NativeSocialSourceCapabilities} = await import('../extraction-jobs/extraction-job-request');
  const {neutralDetailFixture} = await import('../../../../../packages/shared/src/saved-place-card-detail-client/neutral-detail.test-fixtures');
  const {projectNativeSocialDetail} = await import('../saved-place-card-detail/native-detail-presentation');
  const old = neutralDetailFixture();
  const cardId = old.detail.card.id;
  const path = `/api/v2/saved-place-cards/${cardId}`;
  const video = 'https://www.youtube.com/watch?v=DemoPlace3X';
  const preview = 'https://p16-common-sign.tiktokcdn.com/place.jpeg';
  const social = {...old, schemaVersion: 'saved-place-detail.social.v2', detail: {...old.detail,
    sources: {count: 3, hasMore: false, items: [
      {id: '70000000-0000-4000-8000-000000000003', platform: 'TIKTOK', url: 'https://www.tiktok.com/@pinpop/video/1234',
        previewUrl: preview, contentType: 'VIDEO', comparison: null},
      {id: '70000000-0000-4000-8000-000000000002', platform: 'YOUTUBE', url: video,
        previewUrl: 'https://i.ytimg.com/vi/DemoPlace3X/hqdefault.jpg', contentType: 'VIDEO', comparison: null},
      ...old.detail.sources.items,
    ]},
  }};
  const echo = {'X-PinPop-Source-Contract': 'social-v2'};
  const publicFetch = vi.fn<typeof globalThis.fetch>().mockResolvedValue(response(JSON.stringify({
    schemaVersion: 'extraction-source-capabilities.v2', tiktokAdmission: 'DISABLED', youtubeAdmission: 'DISABLED',
  }), 200, 'application/json', {...echo, 'Cache-Control': 'no-store'}));
  const fetch = vi.fn<typeof globalThis.fetch>()
    .mockResolvedValueOnce(response(JSON.stringify(social), 200, 'application/json', echo))
    .mockResolvedValueOnce(response(JSON.stringify(old), 200, 'application/json'));
  const client = new AuthenticatedNativeSavedPlaceCardDetailRequester({apiOrigin: ORIGIN, fetch: fetch as typeof globalThis.fetch,
    placeProfile: 'NAVER_V1', socialCapabilities: new NativeSocialSourceCapabilities(ORIGIN, publicFetch as typeof globalThis.fetch)});
  const result = await client.request(ACCESS, path, cardId);
  if (result.kind !== 'social-detail') throw new Error('Expected social detail');
  expect(result.detail.detail.sources.items.map(source => source.platform)).toEqual(['TIKTOK', 'YOUTUBE', 'PINPOP_MAP']);
  const projected = projectNativeSocialDetail(result.detail, false);
  expect(projected.hero.media).toMatchObject({kind: 'REMOTE', url: preview});
  expect(projected.representativeSourceAction).toMatchObject({url: video, label: 'YouTube 원본 영상 열기'});
  await expect(client.request(ACCESS, path, cardId)).resolves.toMatchObject({kind: 'detail', result: {kind: 'DETAIL_REQUEST_FAILURE'}});
  expect(publicFetch).toHaveBeenCalledOnce();
  for (const [, init] of fetch.mock.calls) expect(new Headers(init?.headers).get('X-PinPop-Source-Contract')).toBe('social-v2');
});
