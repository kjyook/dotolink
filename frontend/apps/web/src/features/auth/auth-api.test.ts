import { describe, expect, it, vi } from 'vitest';

import {
  AUTH_API_REQUEST_DEADLINE_MS,
  AuthApi,
  AuthApiFailure,
  AuthApiTimeoutFailure,
  AuthCsrfCookieFailure,
  readCsrfCookie,
} from './auth-api';

const CSRF = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA';
const ROTATED_CSRF = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAE';

const jsonResponse = (status: number, body: unknown, problem = false): Response =>
  new Response(JSON.stringify(body), {
    status,
    headers: {
      'Content-Type': problem ? 'application/problem+json' : 'application/json',
    },
  });

const problem = (code: string, status: number, retryable: boolean) => ({
  type: 'https://pinpop.example/problems/auth',
  title: 'Authentication request failed',
  status,
  code,
  retryable,
});

describe('Web auth API boundary', () => {
  it.each([
    [200, 'deleted-provider-action-required', true],
    [202, 'deletion-pending', true],
    [200, 'deletion-pending', false],
    [202, 'deleted-provider-action-required', false],
  ])('binds withdrawal status %s to body %s', async (status, state, valid) => {
    const api = new AuthApi({
      fetch: vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(Number(status), { state })),
      cookieHeader: () => `__Host-pinpop_csrf=${CSRF}`,
      origin: () => 'https://pinpop.example',
    });
    if (valid) await expect(api.withdraw(CSRF)).resolves.toEqual({ state });
    else await expect(api.withdraw(CSRF)).rejects.toMatchObject({ kind: 'contract' });
  });

  it('reads one canonical script-visible CSRF cookie only', () => {
    expect(readCsrfCookie(`other=1; __Host-pinpop_csrf=${CSRF}`)).toBe(CSRF);
    expect(() => readCsrfCookie('other=1')).toThrow(AuthCsrfCookieFailure);
    expect(() => readCsrfCookie(`__Host-pinpop_csrf=${CSRF}; __Host-pinpop_csrf=${CSRF}`)).toThrow(
      AuthCsrfCookieFailure,
    );
    expect(() => readCsrfCookie('__Host-pinpop_csrf=bad')).toThrow(AuthCsrfCookieFailure);
  });

  it('classifies a lost CSRF cookie before any refresh request is sent', async () => {
    const requestId = 'pp_rq_v1.cGlucG9wLXJlcS0wMTIzNA';
    const request = vi.fn<typeof fetch>();
    const api = new AuthApi({
      fetch: request,
      cookieHeader: () => '',
      origin: () => 'https://pinpop.example',
    });

    expect(() => api.refresh(requestId)).toThrow(AuthCsrfCookieFailure);
    expect(request).not.toHaveBeenCalled();
  });

  it('uses only relative same-origin auth paths and exact request bodies', async () => {
    const request = vi.fn<typeof fetch>().mockResolvedValue(
      jsonResponse(201, {
        authorizationUrl: 'https://kauth.kakao.com/oauth/authorize?opaque=1',
        expiresAt: '2026-08-21T00:00:00Z',
      }),
    );
    const api = new AuthApi({
      fetch: request,
      cookieHeader: () => `__Host-pinpop_csrf=${CSRF}`,
      origin: () => 'https://pinpop.example',
    });

    await api.startLogin('me');

    expect(request).toHaveBeenCalledTimes(1);
    const [path, init] = request.mock.calls[0] ?? [];
    expect(path).toBe('/api/v1/auth/kakao/login-attempts');
    expect(init?.credentials).toBe('same-origin');
    expect(init?.cache).toBe('no-store');
    expect(init?.body).toBe(JSON.stringify({ channel: 'web', returnTarget: 'me' }));
    expect(new Headers(init?.headers).get('X-PinPop-CSRF')).toBe(CSRF);
  });

  it('keeps withdrawal bound to the confirmed CSRF after the live cookie rotates', async () => {
    const request = vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 204 }));
    const api = new AuthApi({
      fetch: request,
      cookieHeader: () => `__Host-pinpop_csrf=${ROTATED_CSRF}`,
      origin: () => 'https://pinpop.example',
    });

    expect(api.csrfSnapshot()).toBe(ROTATED_CSRF);
    await api.withdraw(CSRF);

    const [, init] = request.mock.calls[0] ?? [];
    expect(new Headers(init?.headers).get('X-PinPop-CSRF')).toBe(CSRF);
  });

  it('parses exact problem bytes and never exposes the raw body in its error', async () => {
    const request = vi
      .fn<typeof fetch>()
      .mockResolvedValue(jsonResponse(401, problem('AUTH_REFRESH_MISSING', 401, false), true));
    const api = new AuthApi({
      fetch: request,
      cookieHeader: () => `__Host-pinpop_csrf=${CSRF}`,
      origin: () => 'https://pinpop.example',
    });

    const failure = await api.refresh('pp_rq_v1.cGlucG9wLXJlcS0wMTIzNA').catch((error) => error);
    expect(failure).toBeInstanceOf(AuthApiFailure);
    expect(failure.problem.code).toBe('AUTH_REFRESH_MISSING');
    expect(failure.message).toBe('Authentication request failed');
    expect(failure.message).not.toContain('AUTH_REFRESH_MISSING');
  });

  it('rejects success JSON with a drifting media type or duplicate member', async () => {
    const badMedia = new AuthApi({
      fetch: vi
        .fn<typeof fetch>()
        .mockResolvedValue(
          new Response('{}', { status: 200, headers: { 'Content-Type': 'text/plain' } }),
        ),
      cookieHeader: () => '',
      origin: () => 'https://pinpop.example',
    });
    await expect(badMedia.bootstrap()).rejects.toMatchObject({ kind: 'contract' });

    const duplicate = new AuthApi({
      fetch: vi
        .fn<typeof fetch>()
        .mockResolvedValue(
          new Response(
            '{"schemaVersion":"1","schemaVersion":"1","provider":"kakao","enabled":false,"policy":null,"channelReady":false}',
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          ),
        ),
      cookieHeader: () => '',
      origin: () => 'https://pinpop.example',
    });
    await expect(duplicate.bootstrap()).rejects.toMatchObject({ kind: 'contract' });
  });

  it('preserves transport errors as a non-terminal typed failure', async () => {
    const api = new AuthApi({
      fetch: vi.fn<typeof fetch>().mockRejectedValue(new Error('private-network-detail')),
      cookieHeader: () => '',
      origin: () => 'https://pinpop.example',
    });
    await expect(api.bootstrap()).rejects.toMatchObject({
      kind: 'transport',
      message: 'Authentication request failed',
      transportOutcome: 'outcome-unknown',
    });

    const proxyFailure = new AuthApi({
      fetch: vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 502 })),
      cookieHeader: () => '',
      origin: () => 'https://pinpop.example',
    });
    await expect(proxyFailure.bootstrap()).rejects.toMatchObject({
      kind: 'transport',
      transportOutcome: 'observed-response',
    });

    const malformedClientFailure = new AuthApi({
      fetch: vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 400 })),
      cookieHeader: () => '',
      origin: () => 'https://pinpop.example',
    });
    await expect(malformedClientFailure.bootstrap()).rejects.toMatchObject({ kind: 'contract' });
  });

  it('preserves canonical backoff and uses a conservative delay for an observed malformed 429', async () => {
    const api = new AuthApi({
      fetch: vi.fn<typeof fetch>().mockResolvedValue(
        new Response(JSON.stringify(problem('AUTH_RATE_LIMITED', 429, true)), {
          status: 429,
          headers: {
            'Content-Type': 'application/problem+json',
            'Retry-After': '60',
          },
        }),
      ),
      cookieHeader: () => `__Host-pinpop_csrf=${CSRF}`,
      origin: () => 'https://pinpop.example',
    });

    await expect(api.startLogin('me')).rejects.toMatchObject({
      kind: 'problem',
      retryAfterSeconds: 60,
      problem: { code: 'AUTH_RATE_LIMITED' },
    });

    const malformed = new AuthApi({
      fetch: vi.fn<typeof fetch>().mockResolvedValue(
        new Response(JSON.stringify(problem('AUTH_RATE_LIMITED', 429, true)), {
          status: 429,
          headers: {
            'Content-Type': 'application/problem+json',
            'Retry-After': '60.0',
          },
        }),
      ),
      cookieHeader: () => `__Host-pinpop_csrf=${CSRF}`,
      origin: () => 'https://pinpop.example',
    });
    await expect(malformed.startLogin('me')).rejects.toMatchObject({
      kind: 'transport',
      retryAfterSeconds: 60,
      transportOutcome: 'observed-response',
    });
  });

  it('maps a mid-body connection failure to transport without weakening the byte cap', async () => {
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new TextEncoder().encode('{"schemaVersion":"1"'));
        controller.error(new Error('private-stream-error'));
      },
    });
    const api = new AuthApi({
      fetch: vi.fn<typeof fetch>().mockResolvedValue(
        new Response(stream, {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
      ),
      cookieHeader: () => '',
      origin: () => 'https://pinpop.example',
    });

    await expect(api.bootstrap()).rejects.toMatchObject({
      kind: 'transport',
      message: 'Authentication request failed',
    });

    const limitedStream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new TextEncoder().encode('{"type":"https://pinpop.example/problems/auth"'));
        controller.error(new Error('private-rate-limit-stream-error'));
      },
    });
    const limited = new AuthApi({
      fetch: vi.fn<typeof fetch>().mockResolvedValue(
        new Response(limitedStream, {
          status: 429,
          headers: {
            'Content-Type': 'application/problem+json',
            'Retry-After': '60',
          },
        }),
      ),
      cookieHeader: () => '',
      origin: () => 'https://pinpop.example',
    });
    await expect(limited.bootstrap()).rejects.toMatchObject({
      kind: 'transport',
      retryAfterSeconds: 60,
      transportOutcome: 'observed-response',
    });
  });

  it('bounds a refresh whose fetch never settles and aborts it best-effort', async () => {
    vi.useFakeTimers();
    try {
      const observedSignals: AbortSignal[] = [];
      const api = new AuthApi({
        fetch: vi.fn<typeof fetch>((_input, init) => {
          if (init?.signal instanceof AbortSignal) observedSignals.push(init.signal);
          return new Promise<Response>(() => undefined);
        }),
        cookieHeader: () => `__Host-pinpop_csrf=${CSRF}`,
        origin: () => 'https://pinpop.example',
      });

      const pending = api.refresh('pp_rq_v1.cGlucG9wLXJlcS0wMTIzNA');
      const rejected = expect(pending).rejects.toBeInstanceOf(AuthApiTimeoutFailure);
      await vi.advanceTimersByTimeAsync(AUTH_API_REQUEST_DEADLINE_MS);

      await rejected;
      expect(observedSignals).toHaveLength(1);
      expect(observedSignals[0]?.aborted).toBe(true);
    } finally {
      vi.useRealTimers();
    }
  });

  it('bounds a refresh whose response body never settles', async () => {
    vi.useFakeTimers();
    try {
      const stalledBody = new ReadableStream<Uint8Array>({
        start() {
          // Headers arrived, but the peer never sends or closes the body.
        },
      });
      const api = new AuthApi({
        fetch: vi.fn<typeof fetch>().mockResolvedValue(
          new Response(stalledBody, {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          }),
        ),
        cookieHeader: () => `__Host-pinpop_csrf=${CSRF}`,
        origin: () => 'https://pinpop.example',
      });

      const pending = api.refresh('pp_rq_v1.cGlucG9wLXJlcS0wMTIzNA');
      const rejected = expect(pending).rejects.toBeInstanceOf(AuthApiTimeoutFailure);
      await vi.advanceTimersByTimeAsync(AUTH_API_REQUEST_DEADLINE_MS);

      await rejected;
    } finally {
      vi.useRealTimers();
    }
  });

  it('keeps a stalled observed 429 or 5xx body out of outcome-unknown recovery', async () => {
    vi.useFakeTimers();
    try {
      for (const { status, headers, retryAfterSeconds } of [
        {
          status: 429,
          headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '60' },
          retryAfterSeconds: 60,
        },
        {
          status: 503,
          headers: { 'Content-Type': 'application/problem+json' },
          retryAfterSeconds: null,
        },
      ]) {
        const stalledBody = new ReadableStream<Uint8Array>({
          start() {
            // The response status is known, but the intermediary never closes its error body.
          },
        });
        const api = new AuthApi({
          fetch: vi
            .fn<typeof fetch>()
            .mockResolvedValue(new Response(stalledBody, { status, headers })),
          cookieHeader: () => '',
          origin: () => 'https://pinpop.example',
        });

        const rejected = expect(api.bootstrap()).rejects.toMatchObject({
          kind: 'transport',
          retryAfterSeconds,
          transportOutcome: 'observed-response',
        });
        await vi.advanceTimersByTimeAsync(AUTH_API_REQUEST_DEADLINE_MS);
        await rejected;
      }
    } finally {
      vi.useRealTimers();
    }
  });

  it('bounds streamed response bytes before strict decoding', async () => {
    const oversized = new Uint8Array(32 * 1_024 + 1);
    oversized.fill(0x20);
    const api = new AuthApi({
      fetch: vi.fn<typeof fetch>().mockResolvedValue(
        new Response(oversized, {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
      ),
      cookieHeader: () => '',
      origin: () => 'https://pinpop.example',
    });

    await expect(api.bootstrap()).rejects.toMatchObject({
      kind: 'contract',
      message: 'Authentication request failed',
    });
  });

  it('keeps oversized observed 429 and 5xx responses retryable while enforcing the cap', async () => {
    const oversized = new Uint8Array(8 * 1_024 + 1);
    oversized.fill(0x20);

    for (const { status, headers, retryAfterSeconds } of [
      {
        status: 429,
        headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '60' },
        retryAfterSeconds: 60,
      },
      {
        status: 503,
        headers: { 'Content-Type': 'application/problem+json' },
        retryAfterSeconds: null,
      },
    ]) {
      const api = new AuthApi({
        fetch: vi
          .fn<typeof fetch>()
          .mockResolvedValue(new Response(oversized, { status, headers })),
        cookieHeader: () => '',
        origin: () => 'https://pinpop.example',
      });

      await expect(api.bootstrap()).rejects.toMatchObject({
        kind: 'transport',
        retryAfterSeconds,
        transportOutcome: 'observed-response',
      });
    }

    const invalidRequest = new AuthApi({
      fetch: vi.fn<typeof fetch>().mockResolvedValue(
        new Response(oversized, {
          status: 400,
          headers: { 'Content-Type': 'application/problem+json' },
        }),
      ),
      cookieHeader: () => '',
      origin: () => 'https://pinpop.example',
    });
    await expect(invalidRequest.bootstrap()).rejects.toMatchObject({ kind: 'contract' });
  });
});
