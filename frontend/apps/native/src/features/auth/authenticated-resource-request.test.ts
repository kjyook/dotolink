import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  AUTH_PROBLEM_RETRYABLE,
  AUTH_PROBLEM_STATUS,
  type AuthProblemCode,
  type SavedPlaceCardBatchRequest,
  type SavedPlaceCardProblemCode,
} from '@pinpop/shared';
import {
  SAVED_PLACE_CARD_PROBLEM_RETRYABLE,
  SAVED_PLACE_CARD_PROBLEM_STATUS,
  SAVED_PLACE_CARD_PROBLEM_TITLE,
  SAVED_PLACE_CARD_PROBLEM_TYPE,
} from '@pinpop/shared/saved-place-card';

import {
  AuthenticatedNativeSavedPlaceCardRequestAborted,
  AuthenticatedNativeSavedPlaceCardRequester,
  SAVED_PLACE_CARD_NATIVE_DEADLINE_MS,
  SAVED_PLACE_CARD_NATIVE_PATH,
  SAVED_PLACE_CARD_NATIVE_SUCCESS_MAX_BYTES,
} from './authenticated-resource-request';

const ORIGIN = 'https://api.pinpop.test';
const ACCESS = `pp_at_v1.${'A'.repeat(43)}`;
const REQUEST: SavedPlaceCardBatchRequest = Object.freeze({
  saveProof: `ppsp1.fixture.${'A'.repeat(16)}.${'A'.repeat(23)}`,
  selectedCandidateIds: Object.freeze(['kc-1-1']),
  idempotencyKey: '10000000-0000-4000-8000-000000000150',
});
const SUCCESS = {
  schemaVersion: 'saved-place-card-batch.v1',
  items: [
    {
      selectionIndex: 0,
      cardId: '20000000-0000-4000-8000-000000000150',
      outcome: 'CREATED',
      revision: 1,
    },
  ],
};

function response(body: unknown, status: number, contentType: string): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': contentType },
  });
}

function savedProblem(code: SavedPlaceCardProblemCode) {
  return {
    type: SAVED_PLACE_CARD_PROBLEM_TYPE,
    title: SAVED_PLACE_CARD_PROBLEM_TITLE,
    status: SAVED_PLACE_CARD_PROBLEM_STATUS[code],
    code,
    retryable: SAVED_PLACE_CARD_PROBLEM_RETRYABLE[code],
  };
}

function authProblem(code: AuthProblemCode) {
  const status = AUTH_PROBLEM_STATUS[code];
  if (status === null) throw new Error('callback-only auth problem');
  return {
    type: 'https://pinpop.example/problems/auth',
    title: 'Authentication request failed',
    status,
    code,
    retryable: AUTH_PROBLEM_RETRYABLE[code],
  };
}

function requester(fetch: typeof globalThis.fetch, now = () => 1_000) {
  return new AuthenticatedNativeSavedPlaceCardRequester({ apiOrigin: ORIGIN, fetch, now });
}

afterEach(() => {
  vi.useRealTimers();
});

describe('Native authenticated saved-place request', () => {
  it('uses the exact Bearer POST boundary and returns decoded success without leaking cookies', async () => {
    const fetch = vi.fn(async (_input: RequestInfo | URL, _init?: RequestInit) =>
      response(SUCCESS, 200, 'application/json'),
    );
    const result = await requester(fetch as typeof globalThis.fetch).request(ACCESS, REQUEST);

    expect(result).toEqual({ kind: 'success', body: SUCCESS });
    expect(fetch).toHaveBeenCalledOnce();
    expect(fetch.mock.calls[0]![0]).toBe(`${ORIGIN}${SAVED_PLACE_CARD_NATIVE_PATH}`);
    const init = fetch.mock.calls[0]![1] as RequestInit;
    expect(init).toMatchObject({
      body: JSON.stringify(REQUEST),
      cache: 'no-store',
      credentials: 'omit',
      method: 'POST',
      redirect: 'error',
    });
    expect(init.headers).toEqual({
      Accept: 'application/json, application/problem+json',
      Authorization: `Bearer ${ACCESS}`,
      'Content-Type': 'application/json',
    });
    expect(JSON.stringify(init)).not.toMatch(/Cookie|saveProof.*Authorization.*saveProof/);
  });

  it('preserves saved-place and Auth problem namespaces for the runtime', async () => {
    const savedFetch = vi.fn(async () =>
      response(savedProblem('SAVED_PLACE_CARD_PROOF_INVALID'), 422, 'application/problem+json'),
    );
    await expect(
      requester(savedFetch as typeof globalThis.fetch).request(ACCESS, REQUEST),
    ).resolves.toEqual({
      kind: 'failure',
      completion: {
        kind: 'saved-place-problem',
        problem: savedProblem('SAVED_PLACE_CARD_PROOF_INVALID'),
      },
    });

    const authFetch = vi.fn(async () =>
      response(authProblem('AUTH_ACCESS_EXPIRED'), 401, 'application/problem+json'),
    );
    await expect(
      requester(authFetch as typeof globalThis.fetch).request(ACCESS, REQUEST),
    ).resolves.toMatchObject({
      kind: 'auth-problem',
      problem: { code: 'AUTH_ACCESS_EXPIRED' },
    });
  });

  it('classifies a pre-status deadline as outcome unknown', async () => {
    vi.useFakeTimers();
    const fetch = vi.fn(() => new Promise<Response>(() => undefined));
    const operation = requester(fetch as typeof globalThis.fetch).request(ACCESS, REQUEST);

    await vi.advanceTimersByTimeAsync(SAVED_PLACE_CARD_NATIVE_DEADLINE_MS);

    await expect(operation).resolves.toEqual({
      kind: 'failure',
      completion: { kind: 'outcome-unknown' },
    });
  });

  it('classifies a stalled body after HTTP 200 as observed response invalid', async () => {
    vi.useFakeTimers();
    const fetch = vi.fn(
      async () =>
        new Response(new ReadableStream<Uint8Array>({ start() {} }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
    );
    const operation = requester(fetch as typeof globalThis.fetch).request(ACCESS, REQUEST);
    await Promise.resolve();

    await vi.advanceTimersByTimeAsync(SAVED_PLACE_CARD_NATIVE_DEADLINE_MS);

    await expect(operation).resolves.toEqual({
      kind: 'failure',
      completion: { kind: 'observed-response-invalid', status: 200, nowEpochMs: 1_000 },
    });
  });

  it('fails closed on an oversized success and rejects caller cancellation distinctly', async () => {
    const oversized = 'x'.repeat(SAVED_PLACE_CARD_NATIVE_SUCCESS_MAX_BYTES + 1);
    const oversizeFetch = vi.fn(
      async () =>
        new Response(oversized, {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
    );
    await expect(
      requester(oversizeFetch as typeof globalThis.fetch).request(ACCESS, REQUEST),
    ).resolves.toMatchObject({
      kind: 'failure',
      completion: { kind: 'observed-response-invalid', status: 200 },
    });

    const abort = new AbortController();
    abort.abort();
    const fetch = vi.fn();
    await expect(
      requester(fetch as typeof globalThis.fetch).request(ACCESS, REQUEST, abort.signal),
    ).rejects.toBeInstanceOf(AuthenticatedNativeSavedPlaceCardRequestAborted);
    expect(fetch).not.toHaveBeenCalled();
  });
});
