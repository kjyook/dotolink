import { afterEach, describe, expect, it, vi } from 'vitest';

import { NativeAuthApi, NativeAuthApiFailure, isOutcomeUnknownNativeAuthFailure } from './auth-api';

const OPAQUE = 'cGlucG9wLWZpeHR1cmUtYWNjZXNzAAAAAAAAAAAAAAA';
const ACCESS = `pp_at_v1.${OPAQUE}`;

function jsonResponse(value: unknown, status = 200): Response {
  return new Response(JSON.stringify(value), {
    status,
    headers: { 'content-type': 'application/json' },
  });
}

describe('Native auth API boundary', () => {
  afterEach(() => vi.useRealTimers());

  it('uses exact absolute origin, redirect error and credential omission', async () => {
    const calls: Array<[RequestInfo | URL, RequestInit | undefined]> = [];
    const request: typeof fetch = vi.fn(async (input, init) => {
      calls.push([input, init]);
      return jsonResponse({
        schemaVersion: '1',
        provider: 'kakao',
        enabled: true,
        policy: {
          termsVersion: '2026-08-01',
          privacyVersion: '2026-08-01',
          termsPath: '/legal/terms/2026-08-01',
          privacyPath: '/legal/privacy/2026-08-01',
        },
        channelReady: true,
      });
    });
    const api = new NativeAuthApi({
      apiOrigin: 'https://api.pinpop.example',
      fetch: request,
    });

    await api.bootstrap();
    expect(request).toHaveBeenCalledWith(
      'https://api.pinpop.example/api/v1/auth/bootstrap?channel=native',
      expect.objectContaining({
        method: 'GET',
        cache: 'no-store',
        credentials: 'omit',
        redirect: 'error',
      }),
    );
    const init = calls[0]?.[1];
    expect(init).toBeDefined();
    expect(new Headers(init?.headers).has('authorization')).toBe(false);
  });

  it('sends Bearer only on the closed authenticated endpoint', async () => {
    const calls: Array<[RequestInfo | URL, RequestInit | undefined]> = [];
    const request: typeof fetch = vi.fn(async (input, init) => {
      calls.push([input, init]);
      return jsonResponse({
        schemaVersion: '1',
        state: 'authenticated',
        provider: 'kakao',
        policyAcceptanceRequired: false,
      });
    });
    const api = new NativeAuthApi({
      apiOrigin: 'https://api.pinpop.example',
      fetch: request,
    });
    await api.me(ACCESS);
    const [url, init] = calls[0]!;
    expect(url).toBe('https://api.pinpop.example/api/v1/auth/me');
    expect(new Headers(init?.headers).get('authorization')).toBe(`Bearer ${ACCESS}`);
    expect(init?.credentials).toBe('omit');
  });

  it('classifies an interrupted 2xx entity as response-unknown', async () => {
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new TextEncoder().encode('{"kind":"session-issued"'));
        controller.error(new Error('socket reset'));
      },
    });
    const api = new NativeAuthApi({
      apiOrigin: 'https://api.pinpop.example',
      fetch: vi.fn(
        async () =>
          new Response(body, {
            status: 200,
            headers: { 'content-type': 'application/json' },
          }),
      ) as typeof fetch,
    });

    const error = await api.exchangeTicket(`pp_nt_v1.${OPAQUE}`, OPAQUE).catch((value) => value);
    expect(isOutcomeUnknownNativeAuthFailure(error)).toBe(true);
  });

  it('never widens an observed 5xx into a response-unknown replay signal', async () => {
    const api = new NativeAuthApi({
      apiOrigin: 'https://api.pinpop.example',
      fetch: vi.fn(
        async () =>
          new Response('upstream failed', {
            status: 503,
            headers: { 'content-type': 'text/plain' },
          }),
      ) as typeof fetch,
    });
    const error = await api.exchangeTicket(`pp_nt_v1.${OPAQUE}`, OPAQUE).catch((value) => value);
    expect(error).toMatchObject({
      kind: 'transport',
      transportOutcome: 'observed-response',
    });
    expect(isOutcomeUnknownNativeAuthFailure(error)).toBe(false);
  });

  it('rejects redirected responses and oversized or widened success bodies', async () => {
    const redirected = new Response('{}', {
      status: 200,
      headers: { 'content-type': 'application/json' },
    });
    Object.defineProperty(redirected, 'redirected', { value: true });
    const api = new NativeAuthApi({
      apiOrigin: 'https://api.pinpop.example',
      fetch: vi.fn(async () => redirected) as typeof fetch,
    });
    await expect(api.me(ACCESS)).rejects.toBeInstanceOf(NativeAuthApiFailure);

    const widened = new NativeAuthApi({
      apiOrigin: 'https://api.pinpop.example',
      fetch: vi.fn(async () =>
        jsonResponse({
          schemaVersion: '1',
          state: 'authenticated',
          provider: 'kakao',
          policyAcceptanceRequired: false,
          userId: 'forbidden',
        }),
      ) as typeof fetch,
    });
    await expect(widened.me(ACCESS)).rejects.toMatchObject({ kind: 'contract' });
  });

  it('requires exact Retry-After semantics for a parsed 429 problem', async () => {
    const api = new NativeAuthApi({
      apiOrigin: 'https://api.pinpop.example',
      fetch: vi.fn(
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
                'content-type': 'application/problem+json',
                'retry-after': '60',
              },
            },
          ),
      ) as typeof fetch,
    });
    await expect(api.me(ACCESS)).rejects.toMatchObject({
      kind: 'problem',
      retryAfterSeconds: 60,
      problem: { code: 'AUTH_RATE_LIMITED' },
    });
  });

  it.each([null, '59', '60, 60'])(
    'rejects malformed Retry-After %s as a contract failure',
    async (retryAfter) => {
      const headers = new Headers({ 'content-type': 'application/problem+json' });
      if (retryAfter !== null) headers.set('retry-after', retryAfter);
      const api = new NativeAuthApi({
        apiOrigin: 'https://api.pinpop.example',
        fetch: vi.fn(
          async () =>
            new Response(
              JSON.stringify({
                type: 'https://pinpop.example/problems/auth',
                title: 'Authentication request failed',
                status: 429,
                code: 'AUTH_RATE_LIMITED',
                retryable: true,
              }),
              { status: 429, headers },
            ),
        ) as typeof fetch,
      });

      await expect(api.me(ACCESS)).rejects.toMatchObject({ kind: 'contract' });
    },
  );
});

it('uses exact credential-free Apple POST boundaries and strict response variants', async () => {
  const proof = {
    state: 'A'.repeat(43),
    verifier: 'A'.repeat(43),
    authorizationCode: 'synthetic-code',
    identityToken: 'e30.e30.c2ln',
  };
  const request = vi
    .fn()
    .mockResolvedValueOnce(
      jsonResponse({
        schemaVersion: '1',
        provider: 'apple',
        enabled: false,
        policy: null,
        channelReady: false,
      }),
    )
    .mockResolvedValueOnce(
      jsonResponse(
        {
          schemaVersion: '1',
          provider: 'apple',
          state: proof.state,
          nonce: proof.state,
          expiresAt: '2026-08-15T07:40:00Z',
        },
        201,
      ),
    )
    .mockResolvedValueOnce(
      jsonResponse({
        schemaVersion: '1',
        kind: 'membership-ticket',
        ticket: `pp_nt_v1.${OPAQUE}`,
        expiresAt: '2026-08-15T07:30:30Z',
        returnTarget: 'me',
      }),
    );
  const api = new NativeAuthApi({ apiOrigin: 'https://api.pinpop.example', fetch: request });
  expect((await api.appleBootstrap()).provider).toBe('apple');
  await api.startAppleLogin('me', proof.verifier);
  await api.completeAppleLogin(proof);
  expect(request.mock.calls.map(([url]) => url)).toEqual([
    'https://api.pinpop.example/api/v1/auth/apple/bootstrap',
    'https://api.pinpop.example/api/v1/auth/apple/login-attempts',
    'https://api.pinpop.example/api/v1/auth/apple/login-attempts/complete',
  ]);
  expect(JSON.parse(request.mock.calls[1]![1].body)).toEqual({
    channel: 'native',
    returnTarget: 'me',
    nativeTicketChallenge: proof.verifier,
  });
  expect(JSON.parse(request.mock.calls[2]![1].body)).toEqual(proof);
  for (const [, init] of request.mock.calls) {
    expect(init).toMatchObject({ credentials: 'omit', redirect: 'error', cache: 'no-store' });
    expect(new Headers(init.headers).has('authorization')).toBe(false);
    expect(new Headers(init.headers).has('cookie')).toBe(false);
  }
  request.mockResolvedValueOnce(
    jsonResponse({
      schemaVersion: '1',
      kind: 'membership-ticket',
      ticket: `pp_nt_v1.${OPAQUE}`,
      expiresAt: '2026-08-15T07:30:30Z',
      returnTarget: 'me',
      identityToken: proof.identityToken,
    }),
  );
  await expect(api.completeAppleLogin(proof)).rejects.toBeInstanceOf(NativeAuthApiFailure);
});

it('accepts only the terminal Apple deletion shape with HTTP 200', async () => {
  const request = vi
    .fn()
    .mockResolvedValueOnce(jsonResponse({ state: 'deleted-provider-action-required' }))
    .mockResolvedValueOnce(jsonResponse({ state: 'deletion-pending' }))
    .mockResolvedValueOnce(
      jsonResponse({ state: 'deleted-provider-action-required', provider: 'apple' }),
    )
    .mockResolvedValueOnce(jsonResponse({ state: 'deleted-provider-action-required' }, 202));
  const api = new NativeAuthApi({ apiOrigin: 'https://api.pinpop.example', fetch: request });
  expect(await api.withdraw(ACCESS)).toEqual({ state: 'deleted-provider-action-required' });
  for (let i = 0; i < 3; i++)
    await expect(api.withdraw(ACCESS)).rejects.toBeInstanceOf(NativeAuthApiFailure);
});


it.each([200, 404, 502])('keeps a proxy HTML %s retryable without marking it response-unknown', async status => {
  const request = vi.fn(async () => new Response('<html>upstream unavailable</html>', {
    status, headers: {'content-type': 'text/html'},
  }));
  const api = new NativeAuthApi({apiOrigin: 'https://api.pinpop.example', fetch: request as typeof fetch});
  const error = await api.refresh(`pp_rt_v1.${OPAQUE}`, 'pp_rq_v1.AAAAAAAAAAAAAAAAAAAAAA').catch(value => value);
  expect(error).toMatchObject({kind: 'transport', transportOutcome: 'observed-response'});
  expect(isOutcomeUnknownNativeAuthFailure(error)).toBe(false);
  expect(request).toHaveBeenCalledTimes(1);
});

it.each(['startLogin', 'confirm', 'withdraw'] as const)('keeps proxy HTML200 retryable for %s without mutation replay', async operation => {
  const request = vi.fn(async () => new Response('<html>proxy unavailable</html>', {
    status: 200, headers: {'content-type': 'text/html'},
  }));
  const api = new NativeAuthApi({apiOrigin: 'https://api.pinpop.example', fetch: request});
  const invoke = () => operation === 'startLogin' ? api.startLogin('map', OPAQUE) : api[operation](ACCESS);
  const error = await invoke().catch(error => error);
  expect(error).toMatchObject({kind: 'transport', transportOutcome: 'observed-response'});
  expect(isOutcomeUnknownNativeAuthFailure(error)).toBe(false);
  expect(request).toHaveBeenCalledOnce();
});

it('retains strict recognized JSON status and legitimate empty204 contracts', async () => {
  const request = vi.fn(async () => jsonResponse({}, 200));
  const api = new NativeAuthApi({apiOrigin: 'https://api.pinpop.example', fetch: request});
  await expect(api.startLogin('map', OPAQUE)).rejects.toMatchObject({kind: 'contract'});
  await expect(api.confirm(ACCESS)).rejects.toMatchObject({kind: 'contract'});
  await expect(api.withdraw(ACCESS)).rejects.toMatchObject({kind: 'contract'});
  request.mockImplementation(async () => new Response(null, {status: 204}));
  await expect(api.confirm(ACCESS)).resolves.toBeUndefined();
  await expect(api.withdraw(ACCESS)).resolves.toBe(204);
});

describe('Kakao native private API', () => {
  it('only exact capability 404 is backward-compatible; redirects and other failures remain failures', async () => {
    const request = vi.fn(async () => new Response('old server', { status: 404 }));
    const api = new NativeAuthApi({ apiOrigin: 'https://api.pinpop.example', fetch: request });
    expect(await api.kakaoNativeCapabilities()).toEqual({ schemaVersion: '1', provider: 'kakao', enabled: false });
    await expect(api.startKakaoNativeLogin('me', OPAQUE)).rejects.toBeInstanceOf(NativeAuthApiFailure);
    for (const status of [403, 410, 500, 503]) {
      request.mockImplementation(async () => new Response('unavailable', { status }));
      await expect(api.kakaoNativeCapabilities()).rejects.toBeInstanceOf(NativeAuthApiFailure);
    }
    const redirected = new Response(null, { status: 404 });
    Object.defineProperty(redirected, 'redirected', { value: true });
    request.mockResolvedValue(redirected);
    await expect(api.kakaoNativeCapabilities()).rejects.toMatchObject({ kind: 'contract' });
  });
  it('rejects widened/malformed capability and observes bounded timeout', async () => {
    const request = vi.fn(async () => jsonResponse({ schemaVersion: '1', provider: 'kakao', enabled: true, extra: true }));
    const api = new NativeAuthApi({ apiOrigin: 'https://api.pinpop.example', fetch: request });
    await expect(api.kakaoNativeCapabilities()).rejects.toMatchObject({ kind: 'contract' });
    vi.useFakeTimers();
    request.mockImplementation(() => new Promise(() => undefined));
    const failure = api.kakaoNativeCapabilities().catch(e => e);
    await vi.advanceTimersByTimeAsync(8000);
    expect(await failure).toBeInstanceOf(NativeAuthApiFailure);
    vi.useRealTimers();
  });
  it('sends only bound proof over HTTPS with private transport, never query/Bearer/cookies', async () => {
    const request = vi.fn(async () => jsonResponse({ schemaVersion: '1', kind: 'membership-ticket', ticket: `pp_nt_v1.${OPAQUE}`, returnTarget: 'me', expiresAt: '2026-08-15T07:30:30Z' }));
    const proof = { state: OPAQUE, verifier: OPAQUE, accessToken: 'synthetic-sdk-proof' };
    const api = new NativeAuthApi({ apiOrigin: 'https://api.pinpop.example', fetch: request });
    await api.completeKakaoNativeLogin(proof);
    expect(request).toHaveBeenCalledTimes(1);
    const [url, init] = request.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe('https://api.pinpop.example/api/v1/auth/kakao/native-login-attempts/complete');
    expect(init).toMatchObject({ method: 'POST', cache: 'no-store', credentials: 'omit', redirect: 'error' });
    expect(JSON.parse(String(init.body))).toEqual(proof);
    expect(new Headers(init.headers).has('authorization')).toBe(false);
    request.mockClear();
    const local = new NativeAuthApi({ apiOrigin: 'http://127.0.0.1:8080', fetch: request });
    expect(() => local.completeKakaoNativeLogin(proof)).toThrow(NativeAuthApiFailure);
    expect(() => local.startKakaoNativeLogin('me', OPAQUE)).toThrow(NativeAuthApiFailure);
    expect(request).not.toHaveBeenCalled();
  });
});
