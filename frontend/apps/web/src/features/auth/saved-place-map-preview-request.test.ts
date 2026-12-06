import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  buildSavedPlaceMapPreviewRequest,
  SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS,
} from '@pinpop/shared/saved-place-map-preview';

import {
  requestSavedPlaceMapPreview,
  SavedPlaceMapPreviewRequestAborted,
} from './saved-place-map-preview-request';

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
    parseSavedPlaceMapPreviewResponse: (
      ...args: Parameters<typeof actual.parseSavedPlaceMapPreviewResponse>
    ) => {
      advanceParseClock();
      return actual.parseSavedPlaceMapPreviewResponse(...args);
    },
  };
});

const item = {
  cardId: '10000000-0000-4000-8000-000000000156',
  displayName: '핀팝 카페',
  longitude: '126.978000000000000',
  latitude: '37.566500000000000',
  libraryCategory: 'CAFE',
  displayCategoryLabel: '카페',
  displayKeywords: ['딸기 라떼'],
} as const;

const success = {
  schemaVersion: 'pinpop-saved-place-map-preview.v1',
  items: [item],
  page: { limit: 100, nextCursor: null },
} as const;

function response(body: unknown, status = 200, contentType = 'application/json'): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': contentType },
  });
}

describe('saved-place map preview browser request', () => {
  afterEach(() => {
    parseDeadlineProbe.advanceMs = 0;
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it('uses only the same-origin GET contract for the bare first page and encoded cursor', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => response(success));
    vi.stubGlobal('fetch', fetch);

    await expect(requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewRequest())).resolves.toEqual({
      kind: 'success',
      response: success,
    });
    await requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewRequest('next+&='));

    expect(fetch.mock.calls[0]?.[0]).toBe('/api/v2/saved-place-map-pins');
    expect(fetch.mock.calls[1]?.[0]).toBe('/api/v2/saved-place-map-pins?cursor=next%2B%26%3D');
    for (const [, init] of fetch.mock.calls) {
      expect(init?.method).toBe('GET');
      expect(init?.cache).toBe('no-store');
      expect(init?.credentials).toBe('same-origin');
      expect(init?.redirect).toBeUndefined();
      const headers = new Headers(init?.headers);
      expect(headers.get('Accept')).toBe('application/json, application/problem+json');
      expect(headers.get('Authorization')).toBeNull();
      expect(headers.get('X-User-Id')).toBeNull();
      expect(headers.get('Content-Type')).toBeNull();
      expect(init?.body).toBeUndefined();
    }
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

    await expect(requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewRequest())).resolves.toEqual({
      kind: 'failure',
      reason: 'AUTH',
    });
    await expect(requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewRequest())).resolves.toEqual({
      kind: 'failure',
      reason: 'HTTP',
    });
    for (let index = 0; index < 3; index += 1) {
      await expect(
        requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewRequest()),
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

    await expect(requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewRequest())).resolves.toEqual({
      kind: 'failure',
      reason: 'DEADLINE',
    });
    await expect(requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewRequest())).resolves.toEqual({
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

    const stalledFetch = requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewRequest());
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
    const stalledBody = requestSavedPlaceMapPreview(buildSavedPlaceMapPreviewRequest());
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
      buildSavedPlaceMapPreviewRequest(),
      controller.signal,
    );
    controller.abort();

    await expect(pending).rejects.toBeInstanceOf(SavedPlaceMapPreviewRequestAborted);
  });
});
