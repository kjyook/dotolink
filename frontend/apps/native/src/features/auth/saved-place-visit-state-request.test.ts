import { afterEach, describe, expect, it, vi } from 'vitest';

import {
  AuthenticatedNativeSavedPlaceVisitStateRequester,
  SAVED_PLACE_VISIT_STATE_REQUEST_DEADLINE_MS,
} from './saved-place-visit-state-request';

const TOKEN = 'pp_at_v1.' + 'A'.repeat(43);
const requestSavedPlaceVisitState = (cardId: string, signal?: AbortSignal) =>
  new AuthenticatedNativeSavedPlaceVisitStateRequester({
    apiOrigin: 'https://api.pinpop.example',
    fetch: globalThis.fetch,
  }).request(TOKEN, cardId, signal);
const CARD_ID = 'abcdef00-0000-4000-8000-000000000001';
const state = {
  schemaVersion: 'pinpop-saved-place-visit-state.v1',
  executionStatus: 'PENDING',
  visitCount: 0,
  lastVisitedAt: null,
  nextPlannedForDate: null,
  activePlan: null,
} as const;

function response(value: unknown, status = 200, headers: Record<string, string> = {}): Response {
  const body = JSON.stringify(value);
  return new Response(body, {
    status,
    headers: {
      'Content-Type': status === 200 ? 'application/json' : 'application/problem+json',
      'Content-Length': String(new TextEncoder().encode(body).byteLength),
      'Cache-Control': 'private, no-store, max-age=0',
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
      ...headers,
    },
  });
}

describe('saved-place visit-state Native request', () => {
  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it.each(['application/problem+json;charset=UTF-8', 'application/problem+json; charset="utf-8"'])(
    'preserves Auth recovery for UTF-8 visit errors: %s',
    async (contentType) => {
      const problem = {
        type: 'https://pinpop.example/problems/auth',
        title: 'Authentication request failed',
        status: 401,
        code: 'AUTH_ACCESS_EXPIRED',
        retryable: true,
      };
      vi.stubGlobal(
        'fetch',
        vi.fn(async () =>
          response(problem, 401, {
            'Content-Type': contentType,
            'Cache-Control': 'no-store',
          }),
        ),
      );
      await expect(requestSavedPlaceVisitState(CARD_ID)).resolves.toEqual({
        kind: 'auth',
        problem,
        retryNotBeforeEpochMs: null,
      });
    },
  );

  it('reads the canonical owner-private state with an exact bounded GET', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => response(state));
    vi.stubGlobal('fetch', fetch);

    await expect(requestSavedPlaceVisitState(CARD_ID)).resolves.toEqual({
      kind: 'success',
      value: state,
    });
    expect(fetch).toHaveBeenCalledOnce();
    expect(fetch.mock.calls[0]?.[0]).toBe(
      `https://api.pinpop.example/api/v1/saved-place-cards/${CARD_ID}/visit-state`,
    );
    expect(fetch.mock.calls[0]?.[1]).toMatchObject({
      method: 'GET',
      cache: 'no-store',
      credentials: 'omit',
      redirect: 'error',
    });
    const headers = new Headers(fetch.mock.calls[0]?.[1]?.headers);
    expect(headers.get('Accept')).toBe('application/json, application/problem+json');
    expect(headers.get('Authorization')).toBe(`Bearer ${TOKEN}`);
    expect(headers.get('X-PinPop-CSRF')).toBeNull();
    expect(headers.get('If-Match')).toBeNull();
  });

  it('keeps visit problems distinct from auth problems', async () => {
    const visitProblem = {
      type: 'https://pinpop.example/problems/saved-place-visit',
      title: 'Saved place visit request failed',
      status: 503,
      code: 'VISIT_TEMPORARILY_UNAVAILABLE',
      retryable: true,
    } as const;
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => response(visitProblem, 503)),
    );
    await expect(requestSavedPlaceVisitState(CARD_ID)).resolves.toEqual({
      kind: 'problem',
      problem: visitProblem,
    });

    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        response(visitProblem, 503, {
          'Content-Type': 'application/problem+json;charset=UTF-8',
        }),
      ),
    );
    await expect(requestSavedPlaceVisitState(CARD_ID)).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: false,
    });

    vi.spyOn(Date, 'now').mockReturnValue(1_000);
    const authProblem = {
      type: 'https://pinpop.example/problems/auth',
      title: 'Authentication request failed',
      status: 429,
      code: 'AUTH_RATE_LIMITED',
      retryable: true,
    } as const;
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        response(authProblem, 429, {
          'Cache-Control': 'no-store',
          Pragma: '',
          'X-Content-Type-Options': '',
          'Retry-After': '60',
        }),
      ),
    );
    await expect(requestSavedPlaceVisitState(CARD_ID)).resolves.toEqual({
      kind: 'auth',
      problem: authProblem,
      retryNotBeforeEpochMs: 61_000,
    });

    const paddedAuth = `${' '.repeat(5_000)}${JSON.stringify(authProblem)}`;
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(paddedAuth, {
            status: 429,
            headers: {
              'Content-Type': 'application/problem+json;charset=UTF-8',
              'Content-Length': String(new TextEncoder().encode(paddedAuth).byteLength),
              'Cache-Control': 'no-store',
              'Retry-After': '60',
            },
          }),
      ),
    );
    await expect(requestSavedPlaceVisitState(CARD_ID)).resolves.toMatchObject({
      kind: 'auth',
      problem: authProblem,
    });

    const oversizedAuth = `${' '.repeat(8_192)}${JSON.stringify(authProblem)}`;
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(oversizedAuth, {
            status: 429,
            headers: {
              'Content-Type': 'application/problem+json;charset=UTF-8',
              'Content-Length': String(new TextEncoder().encode(oversizedAuth).byteLength),
              'Cache-Control': 'no-store',
            },
          }),
      ),
    );
    await expect(requestSavedPlaceVisitState(CARD_ID)).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: false,
    });
  });

  it('rejects non-canonical response framing and card aliases without fetching', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => response(state, 200, { ETag: '"unexpected"' })),
    );
    await expect(requestSavedPlaceVisitState(CARD_ID)).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: false,
    });

    const fetch = vi.fn<typeof globalThis.fetch>();
    vi.stubGlobal('fetch', fetch);
    await expect(requestSavedPlaceVisitState(CARD_ID.toUpperCase())).resolves.toEqual({
      kind: 'transport',
      outcomeUnknown: false,
    });
    expect(fetch).not.toHaveBeenCalled();
  });

  it('requires exact media framing and validates fallback body bytes', async () => {
    for (const contentType of ['application/json; charset=utf-8', 'Application/JSON']) {
      vi.stubGlobal(
        'fetch',
        vi.fn(async () => response(state, 200, { 'Content-Type': contentType })),
      );
      await expect(requestSavedPlaceVisitState(CARD_ID)).resolves.toEqual({
        kind: 'transport',
        outcomeUnknown: false,
      });
    }

    const encoded = new TextEncoder().encode(JSON.stringify(state));
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          ({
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
          }) as Response,
      ),
    );
    await expect(requestSavedPlaceVisitState(CARD_ID)).resolves.toEqual({
      kind: 'success',
      value: state,
    });
  });

  it('settles timeout and caller cancellation as a confirmed read failure', async () => {
    vi.useFakeTimers();
    vi.stubGlobal(
      'fetch',
      vi.fn(() => new Promise<Response>(() => undefined)),
    );
    const timedOut = requestSavedPlaceVisitState(CARD_ID);
    await vi.advanceTimersByTimeAsync(SAVED_PLACE_VISIT_STATE_REQUEST_DEADLINE_MS);
    await expect(timedOut).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });

    const controller = new AbortController();
    const cancelled = requestSavedPlaceVisitState(CARD_ID, controller.signal);
    controller.abort();
    await expect(cancelled).resolves.toEqual({ kind: 'transport', outcomeUnknown: false });
  });
});
