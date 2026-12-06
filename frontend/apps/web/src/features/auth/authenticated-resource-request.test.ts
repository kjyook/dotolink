import { afterEach, describe, expect, it, vi } from 'vitest';
import type { SavedPlaceCardBatchRequest } from '@pinpop/shared/saved-place-card';

import {
  AuthenticatedSavedPlaceCardRequestAborted,
  AuthenticatedSavedPlaceCardRequester,
  SAVED_PLACE_CARD_WEB_DEADLINE_MS,
  SAVED_PLACE_CARD_WEB_PROBLEM_MAX_BYTES,
  SAVED_PLACE_CARD_WEB_SUCCESS_MAX_BYTES,
} from './authenticated-resource-request';

const CSRF = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA';
const REQUEST: SavedPlaceCardBatchRequest = Object.freeze({
  saveProof: 'ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA',
  selectedCandidateIds: Object.freeze(['kc-1-1']),
  idempotencyKey: '10000000-0000-4000-8000-000000000150',
});

const success = () =>
  new Response(
    JSON.stringify({
      schemaVersion: 'saved-place-card-batch.v1',
      items: [
        {
          selectionIndex: 0,
          cardId: '20000000-0000-4000-8000-000000000150',
          outcome: 'CREATED',
          revision: 1,
        },
      ],
    }),
    { status: 200, headers: { 'Content-Type': 'application/json' } },
  );

const authProblem = (code: string, status: number, retryable: boolean) =>
  new Response(
    JSON.stringify({
      type: 'https://pinpop.example/problems/auth',
      title: 'Authentication request failed',
      status,
      code,
      retryable,
    }),
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );

afterEach(() => {
  vi.useRealTimers();
});

function requester(
  request: typeof fetch,
  overrides: Partial<ConstructorParameters<typeof AuthenticatedSavedPlaceCardRequester>[0]> = {},
) {
  return new AuthenticatedSavedPlaceCardRequester({
    fetch: request,
    cookieHeader: () => `__Host-pinpop_csrf=${CSRF}`,
    origin: () => 'https://pinpop.test',
    now: () => 1_000,
    recoverSession: async () => undefined,
    rebindCsrf: async () => undefined,
    ...overrides,
  });
}

describe('authenticated saved-place Web request', () => {
  it('uses the exact relative route, frozen body, CSRF and same-origin credentials', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(success());

    await expect(requester(fetchMock).request(REQUEST)).resolves.toMatchObject({
      kind: 'success',
    });

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [path, init] = fetchMock.mock.calls[0]!;
    expect(path).toBe('/api/v1/saved-place-cards/batch');
    expect(init?.method).toBe('POST');
    expect(init?.body).toBe(JSON.stringify(REQUEST));
    expect(init?.credentials).toBe('same-origin');
    expect(init?.cache).toBe('no-store');
    expect(init?.redirect).toBe('error');
    const headers = new Headers(init?.headers);
    expect(headers.get('X-PinPop-CSRF')).toBe(CSRF);
    expect(headers.has('Authorization')).toBe(false);
  });

  it('single-flights duplicate presses and performs at most one access recovery', async () => {
    const recover = vi.fn(async () => undefined);
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(authProblem('AUTH_ACCESS_EXPIRED', 401, true))
      .mockResolvedValueOnce(success());
    const client = requester(fetchMock, { recoverSession: recover });

    const first = client.request(REQUEST);
    const second = client.request(REQUEST);
    expect(first).toBe(second);
    await expect(first).resolves.toMatchObject({ kind: 'success' });
    expect(recover).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledTimes(2);

    fetchMock.mockResolvedValue(authProblem('AUTH_ACCESS_EXPIRED', 401, true));
    await expect(client.request(REQUEST)).resolves.toMatchObject({
      kind: 'failure',
      completion: { kind: 'auth-action', action: { next: 'refresh-once' } },
    });
    expect(recover).toHaveBeenCalledTimes(1);
  });

  it('rebinds a missing CSRF cookie once without changing the request object', async () => {
    let cookie = '';
    const rebind = vi.fn(async () => {
      cookie = `__Host-pinpop_csrf=${CSRF}`;
    });
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(success());
    const client = requester(fetchMock, { cookieHeader: () => cookie, rebindCsrf: rebind });

    await expect(client.request(REQUEST)).resolves.toMatchObject({ kind: 'success' });
    expect(rebind).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('rebinds one response-rejected CSRF token and stops after the repeated rejection', async () => {
    const rebind = vi.fn(async () => undefined);
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(authProblem('AUTH_CSRF_INVALID', 403, true))
      .mockResolvedValueOnce(authProblem('AUTH_CSRF_INVALID', 403, true));
    const client = requester(fetchMock, { rebindCsrf: rebind });

    await expect(client.request(REQUEST)).resolves.toMatchObject({
      kind: 'failure',
      completion: { kind: 'auth-action', action: { next: 'csrf-rebind-once' } },
    });

    expect(rebind).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledTimes(2);
    const firstBody = fetchMock.mock.calls[0]?.[1]?.body;
    const repeatedBody = fetchMock.mock.calls[1]?.[1]?.body;
    expect(firstBody).toBe(JSON.stringify(REQUEST));
    expect(repeatedBody).toBe(firstBody);
  });

  it('distinguishes pre-status outcome unknown from observed invalid responses', async () => {
    const unknown = requester(
      vi.fn<typeof fetch>().mockRejectedValue(new TypeError('network unavailable')),
    );
    await expect(unknown.request(REQUEST)).resolves.toEqual({
      kind: 'failure',
      completion: { kind: 'outcome-unknown' },
    });

    const invalid = requester(
      vi
        .fn<typeof fetch>()
        .mockResolvedValue(
          new Response('{}', { status: 200, headers: { 'Content-Type': 'text/plain' } }),
        ),
    );
    await expect(invalid.request(REQUEST)).resolves.toMatchObject({
      kind: 'failure',
      completion: { kind: 'observed-response-invalid', status: 200 },
    });
  });

  it('does not depend on a removed BFF outcome header', async () => {
    const response = success();
    response.headers.set('X-PinPop-Saved-Place-Transport-Outcome', 'outcome-unknown');

    await expect(
      requester(vi.fn<typeof fetch>().mockResolvedValue(response)).request(REQUEST),
    ).resolves.toMatchObject({ kind: 'success' });
  });

  it('rejects complete success and problem bodies above their direct-client caps', async () => {
    for (const response of [
      new Response(new Uint8Array(SAVED_PLACE_CARD_WEB_SUCCESS_MAX_BYTES + 1), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
      new Response(new Uint8Array(SAVED_PLACE_CARD_WEB_PROBLEM_MAX_BYTES + 1), {
        status: 400,
        headers: { 'Content-Type': 'application/problem+json' },
      }),
    ]) {
      await expect(
        requester(vi.fn<typeof fetch>().mockResolvedValue(response)).request(REQUEST),
      ).resolves.toMatchObject({
        kind: 'failure',
        completion: { kind: 'observed-response-invalid', status: response.status },
      });
    }
  });

  it('projects the exact auth rate limit into a gated explicit retry', async () => {
    const response = authProblem('AUTH_RATE_LIMITED', 429, true);
    response.headers.set('Retry-After', '60');
    const client = requester(vi.fn<typeof fetch>().mockResolvedValue(response));

    await expect(client.request(REQUEST)).resolves.toMatchObject({
      kind: 'failure',
      completion: {
        kind: 'auth-action',
        action: { next: 'retry-after-backoff' },
        retryNotBeforeEpochMs: 61_000,
      },
    });
  });

  it('settles at the exact deadline even when fetch ignores AbortSignal', async () => {
    vi.useFakeTimers();
    const never = vi.fn<typeof fetch>(() => new Promise(() => undefined));
    const pending = requester(never).request(REQUEST);

    await vi.advanceTimersByTimeAsync(SAVED_PLACE_CARD_WEB_DEADLINE_MS);

    await expect(pending).resolves.toEqual({
      kind: 'failure',
      completion: { kind: 'outcome-unknown' },
    });
  });

  it('classifies interrupted success and problem bodies as outcome unknown', async () => {
    const interrupted = (status: number, contentType: string) =>
      new Response(
        new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(new TextEncoder().encode('{'));
            controller.error(new TypeError('connection reset'));
          },
        }),
        { status, headers: { 'Content-Type': contentType } },
      );

    for (const response of [
      interrupted(200, 'application/json'),
      interrupted(400, 'application/problem+json'),
    ]) {
      await expect(
        requester(vi.fn<typeof fetch>().mockResolvedValue(response)).request(REQUEST),
      ).resolves.toEqual({
        kind: 'failure',
        completion: { kind: 'outcome-unknown' },
      });
    }
  });

  it('settles as outcome unknown when a post-status body ignores AbortSignal', async () => {
    vi.useFakeTimers();
    const stalled = new Response(new ReadableStream<Uint8Array>({ start() {} }), {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    });
    const pending = requester(vi.fn<typeof fetch>().mockResolvedValue(stalled)).request(REQUEST);

    await vi.advanceTimersByTimeAsync(SAVED_PLACE_CARD_WEB_DEADLINE_MS);

    await expect(pending).resolves.toEqual({
      kind: 'failure',
      completion: { kind: 'outcome-unknown' },
    });
  });

  it('settles immediately when the owning controller cancels stale work', async () => {
    const abort = new AbortController();
    const never = vi.fn<typeof fetch>(() => new Promise(() => undefined));
    const pending = requester(never).request(REQUEST, abort.signal);

    abort.abort();

    await expect(pending).rejects.toBeInstanceOf(AuthenticatedSavedPlaceCardRequestAborted);
  });
});
