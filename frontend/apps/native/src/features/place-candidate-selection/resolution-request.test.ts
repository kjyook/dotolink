import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import readyV2Fixture from '../../../../../../backend/src/test/resources/place-resolution/contract/place-resolution-ready-ambiguous-two-candidates.json?raw';

import { createNativePlaceResolutionDevFixtureV3 } from './dev-fixtures';
import {
  PLACE_CANDIDATE_RESOLUTION_DEADLINE_MS,
  PLACE_CANDIDATE_RESOLUTION_ENDPOINT,
  PlaceResolutionRequestError,
  createPlaceResolutionRequestCoordinator,
  requestPlaceCandidateResolution,
  resolveNativePlaceResolutionEndpoint,
} from './resolution-request';
import requestSource from './resolution-request.ts?raw';

const NATIVE_ENDPOINT = 'https://api.pinpop.test/api/v2/place-candidate-resolutions';
const NATIVE_API_ORIGIN = 'https://api.pinpop.test';
const ACCESS_TOKEN = `pp_at_v1.${'A'.repeat(43)}`;
const readyV3Fixture = JSON.stringify(createNativePlaceResolutionDevFixtureV3('ready', true));
type FetchRequest = (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;

function jsonResponse(body: string, status = 200, contentType = 'application/json'): Response {
  return new Response(body, { headers: { 'Content-Type': contentType }, status });
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe('Native place resolution transport', () => {
  it('rejects a missing or non-canonical access token before transport', async () => {
    const request = vi.fn(async () => jsonResponse(readyV3Fixture)) as unknown as typeof fetch;
    for (const token of [null, 'pp_at_v1.bad']) {
      await expect(requestPlaceCandidateResolution(
        'https://www.instagram.com/p/Abcde12345/', new AbortController().signal,
        NATIVE_API_ORIGIN, request, token,
      )).rejects.toMatchObject({ displayKey: 'AUTH_REQUIRED', status: 401 });
    }
    expect(request).not.toHaveBeenCalled();
  });

  it('resolves an absolute API base without allowing credentials or other schemes', () => {
    expect(resolveNativePlaceResolutionEndpoint(undefined)).toBeNull();
    expect(resolveNativePlaceResolutionEndpoint('https://api.pinpop.test')).toBe(NATIVE_ENDPOINT);
    expect(resolveNativePlaceResolutionEndpoint('https://api.pinpop.test/runtime/')).toBeNull();
    expect(resolveNativePlaceResolutionEndpoint('http://api.pinpop.test')).toBeNull();
    expect(resolveNativePlaceResolutionEndpoint('http://127.0.0.1:8080')).toBe(
      'http://127.0.0.1:8080/api/v2/place-candidate-resolutions',
    );
    expect(resolveNativePlaceResolutionEndpoint('file:///tmp/provider')).toBeNull();
    expect(resolveNativePlaceResolutionEndpoint('https://user:secret@api.pinpop.test')).toBeNull();
  });

  it('never attaches the bearer token to an endpoint outside the approved API origin contract', async () => {
    const request = vi.fn(async () => jsonResponse(readyV3Fixture)) as unknown as typeof fetch;

    await expect(requestPlaceCandidateResolution(
      'https://www.instagram.com/p/Abcde12345/',
      new AbortController().signal,
      'https://attacker.example/api/v2/place-candidate-resolutions',
      request,
      ACCESS_TOKEN,
    )).rejects.toMatchObject({ displayKey: 'MISSING_CONFIGURATION', kind: 'DISABLED' });
    expect(request).not.toHaveBeenCalled();
  });

  it('posts the trimmed URL only in the JSON body and never in the endpoint', async () => {
    let capturedEndpoint: unknown = null;
    let capturedInit: RequestInit | undefined;
    let requestCount = 0;
    const request: typeof fetch = async (input, init) => {
      requestCount += 1;
      capturedEndpoint = input;
      capturedInit = init;
      return jsonResponse(readyV3Fixture);
    };

    const response = await requestPlaceCandidateResolution(
      '  https://www.instagram.com/p/Abcde12345/  ',
      new AbortController().signal,
      NATIVE_API_ORIGIN,
      request,
      ACCESS_TOKEN,
    );

    expect(response.status).toBe('READY');
    expect(response.schemaVersion).toBe('instagram-place-candidate-resolution.v3');
    expect(requestCount).toBe(1);
    expect(capturedEndpoint).toBe(NATIVE_ENDPOINT);
    expect(String(capturedEndpoint)).not.toContain('Abcde12345');
    expect(capturedInit?.body).toBe(
      JSON.stringify({ url: 'https://www.instagram.com/p/Abcde12345/' }),
    );
    expect(capturedInit?.cache).toBe('no-store');
    expect(capturedInit?.method).toBe('POST');
    expect(capturedInit?.credentials).toBe('omit');
    expect(capturedInit?.redirect).toBe('error');
    expect((capturedInit?.headers as Record<string, string>).Authorization).toBe(
      `Bearer ${ACCESS_TOKEN}`,
    );
  });

  it.each([
    ['', 'URL_REQUIRED'],
    ['   ', 'URL_REQUIRED'],
    ['not-a-url', 'INVALID_URL'],
    ['http://www.instagram.com/p/Abcde12345/', 'INVALID_URL'],
  ])('rejects %j locally without a network call', async (rawUrl, displayKey) => {
    const request = vi.fn(async () => jsonResponse(readyV3Fixture)) as unknown as typeof fetch;

    await expect(
      requestPlaceCandidateResolution(
        rawUrl,
        new AbortController().signal,
        NATIVE_API_ORIGIN,
        request,
        ACCESS_TOKEN,
      ),
    ).rejects.toMatchObject({ displayKey, kind: 'INPUT', retryable: false });
    expect(request).not.toHaveBeenCalled();
  });

  it('fails closed with a typed disabled error when the API base is unavailable', async () => {
    const request = vi.fn(async () => jsonResponse(readyV3Fixture)) as unknown as typeof fetch;

    await expect(
      requestPlaceCandidateResolution(
        'https://www.instagram.com/p/Abcde12345/',
        new AbortController().signal,
        null,
        request,
        ACCESS_TOKEN,
      ),
    ).rejects.toMatchObject({
      displayKey: 'MISSING_CONFIGURATION',
      kind: 'DISABLED',
      retryable: false,
    });
    expect(request).not.toHaveBeenCalled();
  });

  it('returns typed input problems and folds unregistered codes to safe copy', async () => {
    const known: typeof fetch = async () =>
      jsonResponse(
        JSON.stringify({
          type: 'about:blank',
          title: '지원하지 않는 URL 형식입니다.',
          status: 400,
          code: 'UNSUPPORTED_URL_FORMAT',
          requestId: 'known-problem',
        }),
        400,
        'application/problem+json',
      );
    const unknown: typeof fetch = async () =>
      jsonResponse(
        JSON.stringify({
          type: 'about:blank',
          title: '입력을 확인해 주세요.',
          status: 400,
          code: 'FUTURE_INPUT_RULE',
          requestId: 'future-problem',
        }),
        400,
        'application/problem+json',
      );

    await expect(
      requestPlaceCandidateResolution(
        'https://www.instagram.com/share/Abcde12345/',
        new AbortController().signal,
        NATIVE_API_ORIGIN,
        known,
        ACCESS_TOKEN,
      ),
    ).rejects.toMatchObject({ displayKey: 'UNSUPPORTED_URL_FORMAT', kind: 'INPUT' });
    await expect(
      requestPlaceCandidateResolution(
        'https://www.instagram.com/share/Abcde12345/',
        new AbortController().signal,
        NATIVE_API_ORIGIN,
        unknown,
        ACCESS_TOKEN,
      ),
    ).rejects.toMatchObject({ displayKey: 'UNKNOWN_DIAGNOSTIC', kind: 'INPUT' });
  });

  it('distinguishes an authentication rejection from quota and service failures', async () => {
    const failures = [
      [{
        type: 'https://pinpop.example/problems/auth', title: 'Authentication request failed',
        status: 401, code: 'AUTH_ACCESS_MISSING', retryable: true,
      }, 'AUTH_REQUIRED'],
      [{
        type: 'https://pinpop.example/problems/sync-extraction-admission',
        title: 'Sync extraction admission failed', status: 429,
        code: 'SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED', retryable: true,
      }, 'SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED'],
      [{
        type: 'https://pinpop.example/problems/sync-extraction-admission',
        title: 'Sync extraction admission failed', status: 503,
        code: 'SYNC_EXTRACTION_CAPACITY_UNAVAILABLE', retryable: true,
      }, 'SYNC_EXTRACTION_CAPACITY_UNAVAILABLE'],
    ] as const;
    for (const [body, displayKey] of failures) {
      const request: typeof fetch = async () => jsonResponse(
        JSON.stringify(body), body.status, 'application/problem+json');
      await expect(requestPlaceCandidateResolution(
        'https://www.instagram.com/p/Abcde12345/',
        new AbortController().signal,
        NATIVE_API_ORIGIN,
        request,
        ACCESS_TOKEN,
      )).rejects.toMatchObject({ displayKey, status: body.status });
    }
  });

  it('rejects HTTP/body status drift and non-200 success responses', async () => {
    const body = {
      type: 'https://pinpop.example/problems/sync-extraction-admission',
      title: 'Sync extraction admission failed', status: 429,
      code: 'SYNC_EXTRACTION_USER_QUOTA_EXCEEDED', retryable: true,
    };
    const responses = [
      jsonResponse(JSON.stringify(body), 500, 'application/problem+json'),
      jsonResponse(readyV3Fixture, 201, 'application/json'),
    ];
    for (const response of responses) {
      await expect(requestPlaceCandidateResolution(
        'https://www.instagram.com/p/Abcde12345/', new AbortController().signal,
        NATIVE_API_ORIGIN, async () => response, ACCESS_TOKEN,
      )).rejects.toMatchObject({
        displayKey: 'UNKNOWN_DIAGNOSTIC', kind: 'TRANSPORT', status: response.status,
      });
    }
  });

  it('fails closed for invalid success payloads and response content types', async () => {
    const invalidPayload: typeof fetch = async () =>
      jsonResponse('{"unexpected":true}', 200, 'application/json');
    const obsoleteV2Payload: typeof fetch = async () =>
      jsonResponse(readyV2Fixture, 200, 'application/json');
    const invalidContentType: typeof fetch = async () =>
      jsonResponse(readyV3Fixture, 200, 'text/plain');

    for (const request of [invalidPayload, obsoleteV2Payload, invalidContentType]) {
      await expect(
        requestPlaceCandidateResolution(
          'https://www.instagram.com/p/Abcde12345/',
          new AbortController().signal,
          NATIVE_API_ORIGIN,
          request,
          ACCESS_TOKEN,
        ),
      ).rejects.toBeInstanceOf(PlaceResolutionRequestError);
    }
  });

  it.each([
    { redirected: true, url: '' },
    { redirected: false, url: 'https://attacker.example/api/v2/place-candidate-resolutions' },
  ])('rejects redirected or final-URL-mismatched responses', async (metadata) => {
    const request: typeof fetch = async () => {
      const response = jsonResponse(readyV3Fixture);
      Object.defineProperty(response, 'redirected', { value: metadata.redirected });
      Object.defineProperty(response, 'url', { value: metadata.url });
      return response;
    };
    await expect(requestPlaceCandidateResolution(
      'https://www.instagram.com/p/Abcde12345/', new AbortController().signal,
      NATIVE_API_ORIGIN, request, ACCESS_TOKEN,
    )).rejects.toMatchObject({ displayKey: 'UNKNOWN_DIAGNOSTIC', kind: 'TRANSPORT' });
  });
});

describe('Native place resolution total deadline', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  it.each(['resolve', 'reject'] as const)(
    'bounds an uncooperative fetch at exactly 150 seconds, including late %s',
    async (settlement) => {
      expect(PLACE_CANDIDATE_RESOLUTION_DEADLINE_MS).toBe(150_000);
      const transport = deferred<Response>();
      const lifecycle = new AbortController();
      const remove = vi.spyOn(lifecycle.signal, 'removeEventListener');
      const request = vi.fn<FetchRequest>(() => transport.promise);
      const result = requestPlaceCandidateResolution(
        'https://www.instagram.com/p/Abcde12345/', lifecycle.signal,
        NATIVE_API_ORIGIN, request, ACCESS_TOKEN,
      ).catch((error: unknown) => error);
      const settled = vi.fn();
      void result.then(settled);
      const requestSignal = request.mock.calls[0]![1]!.signal!;

      await vi.advanceTimersByTimeAsync(149_999);
      expect(settled).not.toHaveBeenCalled();
      expect(requestSignal.aborted).toBe(false);
      await vi.advanceTimersByTimeAsync(1);
      const error = await result;
      expect(error).toMatchObject({
        name: 'PlaceResolutionRequestError', displayKey: 'UNKNOWN_DIAGNOSTIC',
        kind: 'TRANSPORT', status: null, retryable: false,
      });
      expect(String(error)).not.toMatch(/Abcde12345|pp_at_v1|api\.pinpop/);
      expect(requestSignal.aborted).toBe(true);
      expect(lifecycle.signal.aborted).toBe(false);
      expect(remove).toHaveBeenCalledWith('abort', expect.any(Function));
      expect(vi.getTimerCount()).toBe(0);

      if (settlement === 'resolve') transport.resolve(jsonResponse(readyV3Fixture));
      else transport.reject(new Error('late transport failure'));
      await vi.advanceTimersByTimeAsync(1);
      expect(settled).toHaveBeenCalledTimes(1);
      expect(request).toHaveBeenCalledTimes(1);
    },
  );

  it('uses the remaining request budget for a slow body, not another 150 seconds', async () => {
    const transport = deferred<Response>();
    const body = deferred<unknown>();
    const response = jsonResponse(readyV3Fixture);
    const readBody = vi.spyOn(response, 'json').mockReturnValue(body.promise);
    const lifecycle = new AbortController();
    const pending = requestPlaceCandidateResolution(
      'https://www.instagram.com/p/Abcde12345/', lifecycle.signal,
      NATIVE_API_ORIGIN, () => transport.promise, ACCESS_TOKEN,
    );
    const rejected = expect(pending).rejects.toMatchObject({ kind: 'TRANSPORT', retryable: false });
    await vi.advanceTimersByTimeAsync(140_000);
    transport.resolve(response);
    await vi.advanceTimersByTimeAsync(0);
    expect(readBody).toHaveBeenCalledOnce();

    vi.advanceTimersByTime(10_000);
    lifecycle.abort();
    await rejected;
    expect(vi.getTimerCount()).toBe(0);
    body.resolve(JSON.parse(readyV3Fixture));
    await vi.advanceTimersByTimeAsync(0);
  });

  it('accepts a body completed after the old Web limit but before the total deadline', async () => {
    const body = deferred<unknown>();
    const response = jsonResponse(readyV3Fixture);
    vi.spyOn(response, 'json').mockReturnValue(body.promise);
    const lifecycle = new AbortController();
    const remove = vi.spyOn(lifecycle.signal, 'removeEventListener');
    const pending = requestPlaceCandidateResolution(
      'https://www.instagram.com/p/Abcde12345/', lifecycle.signal,
      NATIVE_API_ORIGIN, async () => response, ACCESS_TOKEN,
    );
    await vi.advanceTimersByTimeAsync(149_999);
    body.resolve(JSON.parse(readyV3Fixture));
    await expect(pending).resolves.toMatchObject({ status: 'READY' });
    expect(remove).toHaveBeenCalledWith('abort', expect.any(Function));
    expect(vi.getTimerCount()).toBe(0);
  });

  it.each(['fetch', 'body'] as const)('preserves lifecycle abort during %s and discards late completion', async (phase) => {
    const transport = deferred<Response>();
    const body = deferred<unknown>();
    const response = jsonResponse(readyV3Fixture);
    const readBody = vi.spyOn(response, 'json').mockReturnValue(body.promise);
    const lifecycle = new AbortController();
    const remove = vi.spyOn(lifecycle.signal, 'removeEventListener');
    const request = vi.fn<FetchRequest>(() => phase === 'fetch' ? transport.promise : Promise.resolve(response));
    const pending = requestPlaceCandidateResolution(
      'https://www.instagram.com/p/Abcde12345/', lifecycle.signal,
      NATIVE_API_ORIGIN, request, ACCESS_TOKEN,
    );
    const rejected = expect(pending).rejects.toMatchObject({ name: 'AbortError' });
    await vi.advanceTimersByTimeAsync(0);
    expect(readBody).toHaveBeenCalledTimes(phase === 'body' ? 1 : 0);
    lifecycle.abort();
    await rejected;
    expect(request.mock.calls[0]![1]!.signal!.aborted).toBe(true);
    expect(remove).toHaveBeenCalledWith('abort', expect.any(Function));
    expect(vi.getTimerCount()).toBe(0);
    transport.resolve(response);
    body.resolve(JSON.parse(readyV3Fixture));
    await vi.advanceTimersByTimeAsync(0);
    expect(request).toHaveBeenCalledOnce();
  });

  it('does not dispatch an already-cancelled request', async () => {
    const lifecycle = new AbortController();
    lifecycle.abort();
    const request = vi.fn<FetchRequest>();
    await expect(requestPlaceCandidateResolution(
      'https://www.instagram.com/p/Abcde12345/', lifecycle.signal,
      NATIVE_API_ORIGIN, request, ACCESS_TOKEN,
    )).rejects.toMatchObject({ name: 'AbortError' });
    expect(request).not.toHaveBeenCalled();
    expect(vi.getTimerCount()).toBe(0);
  });

  it.each(['fetch', 'body', 'parse'] as const)(
    'rejects late %s completion even when the deadline timer has not run',
    async (phase) => {
      const deadlineAt = Date.now() + 150_000;
      const payload = JSON.parse(readyV3Fixture) as Record<string, unknown>;
      if (phase === 'parse') {
        const schemaVersion = payload.schemaVersion;
        Object.defineProperty(payload, 'schemaVersion', { get() {
          vi.setSystemTime(deadlineAt);
          return schemaVersion;
        } });
      }
      const response = jsonResponse(readyV3Fixture);
      vi.spyOn(response, 'json').mockImplementation(async () => {
        if (phase === 'body') vi.setSystemTime(deadlineAt);
        return payload;
      });
      const request = vi.fn<FetchRequest>(async () => {
        if (phase === 'fetch') vi.setSystemTime(deadlineAt);
        return response;
      });
      await expect(requestPlaceCandidateResolution(
        'https://www.instagram.com/p/Abcde12345/', new AbortController().signal,
        NATIVE_API_ORIGIN, request, ACCESS_TOKEN,
      )).rejects.toMatchObject({ displayKey: 'UNKNOWN_DIAGNOSTIC', kind: 'TRANSPORT', retryable: false });
      expect(request.mock.calls[0]![1]!.signal!.aborted).toBe(true);
      expect(vi.getTimerCount()).toBe(0);
    },
  );

  it.each(['network', 'invalid-json', 'schema', 'problem'] as const)('cleans up after %s failure without retry', async (failure) => {
    const lifecycle = new AbortController();
    const remove = vi.spyOn(lifecycle.signal, 'removeEventListener');
    const request = vi.fn<FetchRequest>(async () => {
      if (failure === 'network') throw new TypeError('private network detail');
      if (failure === 'invalid-json') return jsonResponse('{');
      if (failure === 'schema') return jsonResponse('{}');
      return jsonResponse(JSON.stringify({
        type: 'https://pinpop.example/problems/auth', title: 'Authentication request failed',
        status: 401, code: 'AUTH_ACCESS_MISSING', retryable: true,
      }), 401, 'application/problem+json');
    });
    await expect(requestPlaceCandidateResolution(
      'https://www.instagram.com/p/Abcde12345/', lifecycle.signal,
      NATIVE_API_ORIGIN, request, ACCESS_TOKEN,
    )).rejects.toBeInstanceOf(PlaceResolutionRequestError);
    expect(remove).toHaveBeenCalledWith('abort', expect.any(Function));
    expect(vi.getTimerCount()).toBe(0);
    expect(request).toHaveBeenCalledOnce();
  });
});

describe('Native place resolution latest-request coordinator', () => {
  it('lets only the newest response commit when an older response wins the network race', async () => {
    const coordinator = createPlaceResolutionRequestCoordinator();
    let resolveFirst: ((response: Response) => void) | undefined;
    const firstFetch: typeof fetch = async () =>
      new Promise<Response>((resolve) => {
        resolveFirst = resolve;
      });
    const first = coordinator.begin('https://www.instagram.com/p/First123/');
    const firstResponse = requestPlaceCandidateResolution(
      first.submittedUrl,
      first.signal,
      NATIVE_API_ORIGIN,
      firstFetch,
      ACCESS_TOKEN,
    );
    const firstAborted = expect(firstResponse).rejects.toMatchObject({ name: 'AbortError' });

    const second = coordinator.begin('https://www.instagram.com/p/Second123/');
    const secondResponse = await requestPlaceCandidateResolution(
      second.submittedUrl,
      second.signal,
      NATIVE_API_ORIGIN,
      async () => jsonResponse(readyV3Fixture),
      ACCESS_TOKEN,
    );
    resolveFirst?.(jsonResponse(readyV3Fixture));
    await firstAborted;

    expect(secondResponse.status).toBe('READY');
    expect(first.signal.aborted).toBe(true);
    expect(coordinator.canCommit(first.token)).toBe(false);
    expect(coordinator.canCommit(second.token)).toBe(true);
    expect(coordinator.getSubmittedUrl()).toBe(second.submittedUrl);
  });

  it('clears the request token, in-flight request and submitted URL on route-neutral cleanup', () => {
    const coordinator = createPlaceResolutionRequestCoordinator();
    const lease = coordinator.begin('https://www.instagram.com/p/Cleanup123/');

    coordinator.invalidate();

    expect(lease.signal.aborted).toBe(true);
    expect(coordinator.canCommit(lease.token)).toBe(false);
    expect(coordinator.getSubmittedUrl()).toBeNull();
  });

  it('does not replace an active request when a new submission is locally invalid', () => {
    const coordinator = createPlaceResolutionRequestCoordinator();
    const active = coordinator.begin('https://www.instagram.com/p/Active123/');

    expect(() => coordinator.begin('not-a-url')).toThrow(PlaceResolutionRequestError);
    expect(active.signal.aborted).toBe(false);
    expect(coordinator.canCommit(active.token)).toBe(true);
  });

  it('uses the exact approved API path', () => {
    expect(PLACE_CANDIDATE_RESOLUTION_ENDPOINT).toBe('/api/v2/place-candidate-resolutions');
    expect(requestSource.match(/parsePlaceCandidateResolutionResponseV3\s*\(/g)).toHaveLength(1);
    expect(requestSource).not.toContain('/api/v1/place-candidate-resolutions');
    expect(requestSource).not.toContain('parsePlaceCandidateResolutionResponse(');
    expect(requestSource).not.toMatch(/enable.*flag|readiness/i);
  });
});
