import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  SAVED_PLACE_WALKING_ROUTE_DEFAULT_DEADLINE_MS,
  SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION,
} from '@pinpop/shared/saved-place-walking-route';

import {
  AuthenticatedNativeSavedPlaceWalkingRouteRequester,
  NativeSavedPlaceWalkingRouteRequestAborted,
} from './saved-place-walking-route-request';

// Repository-fixed synthetic non-user fixture; never derived from runtime or actual user data.
const SYNTHETIC_NON_USER_TOKEN = 'pp_at_v1.' + 'A'.repeat(43);
const SYNTHETIC_NON_USER_CARD_ID = '10000000-0000-4000-8000-000000000241';
const SYNTHETIC_NON_USER_ORIGIN = { longitude: 126.978, latitude: 37.5665 } as const;
const TARGET = 'https://api.pinpop.example/api/v2/saved-place-walking-routes';
const SYNTHETIC_NON_USER_SUCCESS = {
  schemaVersion: 'pinpop-saved-place-walking-route.v2',
  route: {
    mode: 'WALK',
    distanceMeters: 1_420,
    durationSeconds: 1_020,
    geometry: {
      type: 'LineString',
      coordinates: [
        [126.978, 37.5665],
        [126.984, 37.571],
      ],
    },
    provider: 'KAKAO_MAP',
    attribution: { displayText: '카카오맵 제공' },
  },
} as const;

function response(
  body: unknown,
  status = 200,
  contentType = 'application/json',
  url = TARGET,
): Response {
  const value = new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': contentType },
  });
  Object.defineProperties(value, {
    redirected: { configurable: true, value: false },
    url: { configurable: true, value: url },
  });
  return value;
}

function request(signal?: AbortSignal) {
  return new AuthenticatedNativeSavedPlaceWalkingRouteRequester({
    apiOrigin: 'https://api.pinpop.example',
    fetch: globalThis.fetch,
  }).request(
    SYNTHETIC_NON_USER_TOKEN,
    SYNTHETIC_NON_USER_CARD_ID,
    SYNTHETIC_NON_USER_ORIGIN,
    signal,
  );
}

describe('Native saved-place walking-route request', () => {
  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it('sends the sole bounded Bearer POST to the approved origin without redirect following', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => response(SYNTHETIC_NON_USER_SUCCESS));
    vi.stubGlobal('fetch', fetch);

    await expect(request()).resolves.toEqual({
      kind: 'success',
      response: SYNTHETIC_NON_USER_SUCCESS,
    });
    expect(fetch).toHaveBeenCalledOnce();
    expect(fetch.mock.calls[0]?.[0]).toBe(TARGET);
    const init = fetch.mock.calls[0]?.[1];
    expect(init).toMatchObject({
      method: 'POST',
      cache: 'no-store',
      credentials: 'omit',
      redirect: 'error',
    });
    expect(new Headers(init?.headers)).toEqual(expect.objectContaining({}));
    const headers = new Headers(init?.headers);
    expect(headers.get('Authorization')).toBe(`Bearer ${SYNTHETIC_NON_USER_TOKEN}`);
    expect(headers.get('Accept')).toBe('application/json, application/problem+json');
    expect(headers.get('Content-Type')).toBe('application/json');
    expect(JSON.parse(String(init?.body))).toEqual({
      schemaVersion: SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION,
      cardId: SYNTHETIC_NON_USER_CARD_ID,
      origin: SYNTHETIC_NON_USER_ORIGIN,
    });
    expect(headers.get('X-User-Id')).toBeNull();
  });

  it('keeps typed not-enabled distinct from auth and malformed failures', async () => {
    const notEnabled = {
      type: 'https://pinpop.example/problems/saved-place-walking-route',
      title: 'Saved place walking route request failed',
      status: 503,
      code: 'WALKING_ROUTE_NOT_ENABLED',
      retryable: false,
    } as const;
    const auth = {
      type: 'https://pinpop.example/problems/auth',
      title: 'Authentication request failed',
      status: 401,
      code: 'AUTH_ACCESS_MISSING',
      retryable: true,
    } as const;
    const responses = [
      response(notEnabled, 503, 'application/problem+json'),
      response(auth, 401, 'application/problem+json'),
      response(SYNTHETIC_NON_USER_SUCCESS, 200, 'text/plain'),
    ];
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => responses.shift() as Response),
    );

    await expect(request()).resolves.toEqual({ kind: 'feature-problem', problem: notEnabled });
    await expect(request()).resolves.toEqual({ kind: 'auth-problem', problem: auth });
    await expect(request()).resolves.toEqual({
      kind: 'local-failure',
      reason: 'INVALID_RESPONSE',
      retryable: false,
    });
  });

  it.each([
    ['WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED', false],
    ['WALKING_ROUTE_RATE_LIMITED', true],
  ] as const)('keeps %s distinct on HTTP 429', async (code, retryable) => {
    const quota = {
      type: 'https://pinpop.example/problems/saved-place-walking-route',
      title: 'Saved place walking route request failed',
      status: 429,
      code,
      retryable,
    } as const;
    const fetch = vi.fn<typeof globalThis.fetch>(async () =>
      response(quota, 429, 'application/problem+json'),
    );
    vi.stubGlobal('fetch', fetch);

    await expect(request()).resolves.toEqual({ kind: 'feature-problem', problem: quota });
    expect(fetch).toHaveBeenCalledOnce();
  });

  it('rejects a redirected or foreign final response before consuming its body', async () => {
    const redirected = response(
      SYNTHETIC_NON_USER_SUCCESS,
      200,
      'application/json',
      'https://other.example/result',
    );
    Object.defineProperty(redirected, 'redirected', { value: true });
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => redirected),
    );
    await expect(request()).resolves.toEqual({
      kind: 'local-failure',
      reason: 'INVALID_RESPONSE',
      retryable: false,
    });
  });

  it('normalizes a transport rejection to a retryable network failure', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        throw new Error('synthetic transport failure');
      }),
    );

    await expect(request()).resolves.toEqual({
      kind: 'local-failure',
      reason: 'NETWORK',
      retryable: true,
    });
  });

  it('settles an ignored fetch stall at the request deadline', async () => {
    vi.useFakeTimers();
    vi.stubGlobal(
      'fetch',
      vi.fn(() => new Promise<Response>(() => undefined)),
    );
    const pending = request();
    await vi.advanceTimersByTimeAsync(SAVED_PLACE_WALKING_ROUTE_DEFAULT_DEADLINE_MS);
    await expect(pending).resolves.toEqual({
      kind: 'local-failure',
      reason: 'REQUEST_DEADLINE',
      retryable: true,
    });
  });

  it('keeps caller cancellation outside the visible route result', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(() => new Promise<Response>(() => undefined)),
    );
    const controller = new AbortController();
    const pending = request(controller.signal);
    controller.abort();
    await expect(pending).rejects.toBeInstanceOf(NativeSavedPlaceWalkingRouteRequestAborted);
  });
});
