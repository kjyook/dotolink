import { afterEach, describe, expect, it, vi } from 'vitest';
import { SAVED_PLACE_LIBRARY_PROBLEM_BODY_CAP_BYTES } from '@pinpop/shared/saved-place-card-library-list-client';

import {
  requestSavedPlaceLibraryList,
  SavedPlaceLibraryListRequestAborted,
} from './saved-place-library-list-request';

const cursor = `ppcq1.k1.${Buffer.alloc(41).toString('base64url')}.${Buffer.alloc(32).toString('base64url')}`;
const emptyList = {
  schemaVersion: 'pinpop-saved-place-card-list.v1',
  items: [],
  page: { limit: 20, nextCursor: null },
};

function authProblem(code: string, status: number, retryable: boolean): Response {
  return new Response(
    JSON.stringify({
      type: 'https://pinpop.example/problems/auth',
      title: 'Authentication request failed',
      status,
      code,
      retryable,
    }),
    {
      status,
      headers: { 'Content-Type': 'application/problem+json' },
    },
  );
}

describe('saved-place library browser request', () => {
  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it('uses only the same-origin GET and optional opaque cursor', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>().mockImplementation(
      async () =>
        new Response(JSON.stringify(emptyList), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
    );
    vi.stubGlobal('fetch', fetch);

    await expect(requestSavedPlaceLibraryList({}, false)).resolves.toEqual({
      kind: 'success',
      response: emptyList,
    });
    await expect(requestSavedPlaceLibraryList({ cursor }, false)).resolves.toEqual({
      kind: 'success',
      response: emptyList,
    });
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(fetch.mock.calls[0]?.[0]).toBe('/api/v1/saved-place-cards');
    expect(fetch.mock.calls[1]?.[0]).toBe(
      `/api/v1/saved-place-cards?${new URLSearchParams({ cursor }).toString()}`,
    );
    for (const call of fetch.mock.calls) {
      const init = call[1];
      expect(init?.method).toBe('GET');
      expect(init?.cache).toBe('no-store');
      expect(init?.credentials).toBe('same-origin');
      expect(init?.redirect).toBe('error');
      const headers = new Headers(init?.headers);
      expect(headers.get('Authorization')).toBeNull();
      expect(headers.get('X-User-Id')).toBeNull();
    }
  });

  it('projects auth recovery once and then fails closed to login', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => authProblem('AUTH_ACCESS_EXPIRED', 401, true)),
    );
    const first = await requestSavedPlaceLibraryList({}, false);
    expect(first).toMatchObject({
      kind: 'failure',
      failure: {
        kind: 'auth',
        projection: {
          result: 'auto-auth-once',
          operation: 'refresh',
          maxAttempts: 1,
        },
      },
    });
    const repeated = await requestSavedPlaceLibraryList({}, true);
    expect(repeated).toMatchObject({
      kind: 'failure',
      failure: {
        kind: 'auth',
        projection: { result: 'auth-required', action: 'login' },
      },
    });
  });

  it('requires the exact server not-before for backoff', async () => {
    const now = vi.spyOn(Date, 'now').mockReturnValue(1_000);
    const withoutHeader = vi.fn(async () => authProblem('AUTH_INTERNAL_RETRYABLE', 503, true));
    vi.stubGlobal('fetch', withoutHeader);
    const invalid = await requestSavedPlaceLibraryList({}, false);
    expect(invalid).toMatchObject({
      kind: 'failure',
      failure: { kind: 'auth', projection: { result: 'terminal' } },
    });

    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        const response = authProblem('AUTH_INTERNAL_RETRYABLE', 503, true);
        response.headers.set('Retry-After', '60');
        return response;
      }),
    );
    const valid = await requestSavedPlaceLibraryList({}, false);
    expect(valid).toMatchObject({
      kind: 'failure',
      failure: {
        kind: 'auth',
        projection: {
          result: 'retryable',
          action: 'retry',
          retryNotBeforeEpochMs: 61_000,
        },
      },
    });
    expect(now).toHaveBeenCalled();
  });

  it('maps typed query problems and hostile response boundaries', async () => {
    const responses = [
      new Response(
        JSON.stringify({
          type: 'https://pinpop.example/problems/saved-place-card-query',
          title: 'Saved place card query failed',
          status: 503,
          code: 'PLACE_CARD_TEMPORARILY_UNAVAILABLE',
          retryable: true,
        }),
        { status: 503, headers: { 'Content-Type': 'application/problem+json' } },
      ),
      new Response('{}', { status: 200, headers: { 'Content-Type': 'text/plain' } }),
      new Response('{', { status: 200, headers: { 'Content-Type': 'application/json' } }),
      new Response(new Uint8Array(256 * 1024 + 1), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    ];
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => responses.shift() as Response),
    );
    await expect(requestSavedPlaceLibraryList({}, false)).resolves.toMatchObject({
      kind: 'failure',
      failure: {
        kind: 'query-problem',
        problem: { code: 'PLACE_CARD_TEMPORARILY_UNAVAILABLE' },
      },
    });
    await expect(requestSavedPlaceLibraryList({}, false)).resolves.toEqual({
      kind: 'failure',
      failure: { kind: 'transport', reason: 'wrong-media-type' },
    });
    await expect(requestSavedPlaceLibraryList({}, false)).resolves.toEqual({
      kind: 'failure',
      failure: { kind: 'transport', reason: 'response-parse-failed' },
    });
    await expect(requestSavedPlaceLibraryList({}, false)).resolves.toEqual({
      kind: 'failure',
      failure: { kind: 'transport', reason: 'success-body-oversize' },
    });
  });

  it('rejects a problem response above the direct-client problem cap', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(new Uint8Array(SAVED_PLACE_LIBRARY_PROBLEM_BODY_CAP_BYTES + 1), {
            status: 400,
            headers: { 'Content-Type': 'application/problem+json' },
          }),
      ),
    );

    await expect(requestSavedPlaceLibraryList({}, false)).resolves.toEqual({
      kind: 'failure',
      failure: { kind: 'transport', reason: 'problem-body-oversize' },
    });
  });

  it('does not turn caller cancellation into a query state', async () => {
    const controller = new AbortController();
    controller.abort();
    await expect(requestSavedPlaceLibraryList({}, false, controller.signal)).rejects.toBeInstanceOf(
      SavedPlaceLibraryListRequestAborted,
    );
  });

  it('bounds a stalled response body and distinguishes caller cancellation', async () => {
    vi.useFakeTimers();
    const responseFor = (signal: AbortSignal) =>
      new Response(
        new ReadableStream<Uint8Array>({
          start(controller) {
            signal.addEventListener(
              'abort',
              () => controller.error(new DOMException('aborted', 'AbortError')),
              { once: true },
            );
          },
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      );
    vi.stubGlobal(
      'fetch',
      vi.fn(async (_input, init) => responseFor(init?.signal as AbortSignal)),
    );

    const timedOut = requestSavedPlaceLibraryList({}, false);
    await vi.advanceTimersByTimeAsync(8_000);
    await expect(timedOut).resolves.toEqual({
      kind: 'failure',
      failure: { kind: 'transport', reason: 'timeout' },
    });

    const caller = new AbortController();
    const cancelled = requestSavedPlaceLibraryList({}, false, caller.signal);
    caller.abort();
    await expect(cancelled).rejects.toBeInstanceOf(SavedPlaceLibraryListRequestAborted);
  });

  it('settles at the deadline even when fetch and response bodies ignore AbortSignal', async () => {
    vi.useFakeTimers();
    vi.stubGlobal(
      'fetch',
      vi.fn(() => new Promise<Response>(() => undefined)),
    );

    const stalledFetch = requestSavedPlaceLibraryList({}, false);
    await vi.advanceTimersByTimeAsync(8_000);
    await expect(stalledFetch).resolves.toEqual({
      kind: 'failure',
      failure: { kind: 'transport', reason: 'timeout' },
    });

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
    const stalledBody = requestSavedPlaceLibraryList({}, false);
    await vi.advanceTimersByTimeAsync(8_000);
    await expect(stalledBody).resolves.toEqual({
      kind: 'failure',
      failure: { kind: 'transport', reason: 'timeout' },
    });
  });

  it('settles caller cancellation even when fetch ignores AbortSignal', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(() => new Promise<Response>(() => undefined)),
    );
    const controller = new AbortController();
    const pending = requestSavedPlaceLibraryList({}, false, controller.signal);

    controller.abort();

    await expect(pending).rejects.toBeInstanceOf(SavedPlaceLibraryListRequestAborted);
  });
});
