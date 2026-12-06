import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  SAVED_PLACE_WALKING_ROUTE_DEFAULT_DEADLINE_MS,
  SAVED_PLACE_WALKING_ROUTE_DEFAULT_LIMITS,
} from '@pinpop/shared/saved-place-walking-route';

import {
  recoverSavedPlaceWalkingRoutePrincipal,
  SavedPlaceWalkingRouteRequestAborted,
  SavedPlaceWalkingRouteRequester,
} from './saved-place-walking-route-request';

// Repository-fixed synthetic non-user fixtures; no value comes from runtime or a provider.
const CSRF = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA';
const CARD_ID = '20000000-0000-4000-8000-000000000239';
const ORIGIN = Object.freeze({ longitude: 126.978, latitude: 37.5665 });
const ENDPOINT = 'https://pinpop.test/api/v2/saved-place-walking-routes';

function withUrl(response: Response, url = ENDPOINT): Response {
  Object.defineProperty(response, 'url', { configurable: true, value: url });
  return response;
}

function success(): Response {
  return withUrl(
    new Response(
      JSON.stringify({
        schemaVersion: 'pinpop-saved-place-walking-route.v2',
        route: {
          mode: 'WALK',
          distanceMeters: 1_450,
          durationSeconds: 1_020,
          geometry: {
            type: 'LineString',
            coordinates: [
              [126.978, 37.5665],
              [127.01, 37.57],
            ],
          },
          provider: 'KAKAO_MAP',
          attribution: { displayText: '카카오맵 제공' },
        },
      }),
      { status: 200, headers: { 'Content-Type': 'application/json' } },
    ),
  );
}

function problem(code: string, status: number, retryable: boolean): Response {
  return withUrl(
    new Response(
      JSON.stringify({
        type: 'https://pinpop.example/problems/saved-place-walking-route',
        title: 'Saved place walking route request failed',
        status,
        code,
        retryable,
      }),
      { status, headers: { 'Content-Type': 'application/problem+json' } },
    ),
  );
}

function authProblem(code: string, status: number, retryable: boolean): Response {
  return withUrl(
    new Response(
      JSON.stringify({
        type: 'https://pinpop.example/problems/auth',
        title: 'Authentication request failed',
        status,
        code,
        retryable,
      }),
      { status, headers: { 'Content-Type': 'application/problem+json' } },
    ),
  );
}

function requester(
  fetchMock: typeof fetch,
  overrides: Partial<ConstructorParameters<typeof SavedPlaceWalkingRouteRequester>[0]> = {},
) {
  return new SavedPlaceWalkingRouteRequester({
    fetch: fetchMock,
    cookieHeader: () => `__Host-pinpop_csrf=${CSRF}`,
    origin: () => 'https://pinpop.test',
    recoverSession: async () => undefined,
    rebindCsrf: async () => undefined,
    ...overrides,
  });
}

afterEach(() => vi.useRealTimers());

describe('saved-place walking-route browser request', () => {
  it('uses one same-origin CSRF POST and keeps private values out of URL and headers', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(success());

    await expect(requester(fetchMock).request(CARD_ID, ORIGIN)).resolves.toMatchObject({
      kind: 'success',
      response: { route: { provider: 'KAKAO_MAP' } },
    });

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [path, init] = fetchMock.mock.calls[0]!;
    expect(path).toBe('/api/v2/saved-place-walking-routes');
    expect(String(path)).not.toMatch(/ready|availability|126\.978|37\.5665|20000000/);
    expect(init).toMatchObject({
      cache: 'no-store',
      credentials: 'same-origin',
      method: 'POST',
      redirect: 'error',
    });
    const headers = new Headers(init?.headers);
    expect(headers.get('X-PinPop-CSRF')).toBe(CSRF);
    expect([...headers.values()].join(' ')).not.toContain(CARD_ID);
    expect(JSON.parse(String(init?.body))).toEqual({
      schemaVersion: 'pinpop-saved-place-walking-route-request.v2',
      cardId: CARD_ID,
      origin: ORIGIN,
    });
  });

  it('maps not-enabled as the typed non-retryable feature problem', async () => {
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValue(problem('WALKING_ROUTE_NOT_ENABLED', 503, false));

    await expect(requester(fetchMock).request(CARD_ID, ORIGIN)).resolves.toMatchObject({
      kind: 'feature-problem',
      problem: { code: 'WALKING_ROUTE_NOT_ENABLED', retryable: false },
    });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED', false],
    ['WALKING_ROUTE_RATE_LIMITED', true],
  ] as const)('keeps %s distinct on HTTP 429', async (code, retryable) => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(problem(code, 429, retryable));

    await expect(requester(fetchMock).request(CARD_ID, ORIGIN)).resolves.toMatchObject({
      kind: 'feature-problem',
      problem: { code, status: 429, retryable },
    });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('rejects an auth-shaped error with a non-problem media type without recovery', async () => {
    const recoverSession = vi.fn(async () => undefined);
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      withUrl(
        new Response(
          JSON.stringify({
            type: 'https://pinpop.example/problems/auth',
            title: 'Authentication request failed',
            status: 401,
            code: 'AUTH_ACCESS_EXPIRED',
            retryable: true,
          }),
          { status: 401, headers: { 'Content-Type': 'text/html' } },
        ),
      ),
    );

    await expect(
      requester(fetchMock, { recoverSession }).request(CARD_ID, ORIGIN),
    ).resolves.toEqual({
      kind: 'local-failure',
      reason: 'INVALID_RESPONSE',
      retryable: false,
    });
    expect(recoverSession).not.toHaveBeenCalled();
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('rejects a changed final origin even when the response body is otherwise valid', async () => {
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValue(withUrl(success(), 'https://redirected.example/route'));

    await expect(requester(fetchMock).request(CARD_ID, ORIGIN)).resolves.toEqual({
      kind: 'local-failure',
      reason: 'INVALID_RESPONSE',
      retryable: false,
    });
  });

  it('uses each auth recovery at most once within the request deadline', async () => {
    const recoverSession = vi.fn(async () => undefined);
    const rebindCsrf = vi.fn(async () => undefined);
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(authProblem('AUTH_ACCESS_EXPIRED', 401, true))
      .mockResolvedValueOnce(authProblem('AUTH_CSRF_INVALID', 403, true))
      .mockResolvedValueOnce(success());

    await expect(
      requester(fetchMock, { recoverSession, rebindCsrf }).request(CARD_ID, ORIGIN),
    ).resolves.toMatchObject({ kind: 'success' });
    expect(recoverSession).toHaveBeenCalledTimes(1);
    expect(rebindCsrf).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledTimes(3);
  });

  it('does not commit a late access recovery after the bound principal ends', async () => {
    let settleRecovery!: (value: string) => void;
    let markRecoveryStarted!: () => void;
    const recoveryStarted = new Promise<void>((resolve) => {
      markRecoveryStarted = resolve;
    });
    let principalEpoch = 7;
    let principalActive = true;
    const activate = vi.fn();
    const recoverSession = () =>
      recoverSavedPlaceWalkingRoutePrincipal(
        () => principalActive && principalEpoch === 7,
        () =>
          new Promise<string>((resolve) => {
            settleRecovery = resolve;
            markRecoveryStarted();
          }),
        activate,
      );
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValue(authProblem('AUTH_ACCESS_EXPIRED', 401, true));

    const pending = requester(fetchMock, { recoverSession }).request(CARD_ID, ORIGIN);
    await recoveryStarted;
    principalActive = false;
    principalEpoch = 8;
    settleRecovery('late account');

    await expect(pending).resolves.toMatchObject({
      kind: 'auth-problem',
      problem: { code: 'AUTH_ACCESS_EXPIRED' },
    });
    expect(activate).not.toHaveBeenCalled();
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('bounds body reading and the absolute request deadline', async () => {
    const oversized = withUrl(
      new Response(
        new Uint8Array(SAVED_PLACE_WALKING_ROUTE_DEFAULT_LIMITS.successBodyMaxBytes + 1),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ),
    );
    await expect(
      requester(vi.fn<typeof fetch>().mockResolvedValue(oversized)).request(CARD_ID, ORIGIN),
    ).resolves.toMatchObject({ kind: 'local-failure', reason: 'INVALID_RESPONSE' });

    vi.useFakeTimers();
    const pending = requester(vi.fn<typeof fetch>(() => new Promise(() => undefined))).request(
      CARD_ID,
      ORIGIN,
    );
    await vi.advanceTimersByTimeAsync(SAVED_PLACE_WALKING_ROUTE_DEFAULT_DEADLINE_MS);
    await expect(pending).resolves.toEqual({
      kind: 'local-failure',
      reason: 'REQUEST_DEADLINE',
      retryable: true,
    });
  });

  it('honours caller cancellation and does not reinterpret it as a retryable failure', async () => {
    const controller = new AbortController();
    const pending = requester(vi.fn<typeof fetch>(() => new Promise(() => undefined))).request(
      CARD_ID,
      ORIGIN,
      controller.signal,
    );
    controller.abort();

    await expect(pending).rejects.toBeInstanceOf(SavedPlaceWalkingRouteRequestAborted);
  });
});
