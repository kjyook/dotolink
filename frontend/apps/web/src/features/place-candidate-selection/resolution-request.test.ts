import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { createWebPlaceResolutionDevFixtureV3 } from './dev-fixtures';
import {
  PLACE_CANDIDATE_RESOLUTION_DEADLINE_MS,
  PLACE_CANDIDATE_RESOLUTION_ENDPOINT,
  PLACE_CANDIDATE_RESOLUTION_REQUEST_MAX_BYTES,
  PLACE_CANDIDATE_RESOLUTION_RESPONSE_MAX_BYTES,
  PlaceResolutionRequestError,
  createPlaceResolutionRequestCoordinator,
  requestPlaceCandidateResolution,
} from './resolution-request';

const SUBMITTED_URL = 'https://www.instagram.com/p/Abcde12345/';

function responseFixture(): string {
  return JSON.stringify(createWebPlaceResolutionDevFixtureV3('ready', 'test'));
}

function jsonResponse(
  body: BodyInit | null,
  status = 200,
  contentType: string | null = 'application/json',
  extraHeaders: HeadersInit = {},
): Response {
  const headers = new Headers(extraHeaders);
  if (contentType !== null) headers.set('Content-Type', contentType);
  return new Response(body, { headers, status });
}

function withTransportMetadata(
  response: Response,
  metadata: { readonly redirected?: boolean; readonly url?: string },
): Response {
  if (metadata.redirected !== undefined) {
    Object.defineProperty(response, 'redirected', { value: metadata.redirected });
  }
  if (metadata.url !== undefined) {
    Object.defineProperty(response, 'url', { value: metadata.url });
  }
  return response;
}

function urlAtEncodedBodySize(size: number): string {
  const prefix = 'https://www.instagram.com/p/';
  const prefixSize = new TextEncoder().encode(JSON.stringify({ url: prefix })).byteLength;
  return `${prefix}${'a'.repeat(size - prefixSize)}`;
}

function problem(status: number, code = 'INVALID_REQUEST'): string {
  return JSON.stringify({
    type: 'about:blank',
    title: 'Request rejected',
    status,
    code,
    requestId: 'synthetic-problem',
  });
}

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

beforeEach(() => {
  vi.stubGlobal('document', { cookie: `__Host-pinpop_csrf=${'A'.repeat(43)}` });
});

describe('Web place resolution browser transport', () => {
  it('posts exactly once to the relative same-origin v2 route with the closed request contract', async () => {
    const request = vi.fn<typeof fetch>(async () => jsonResponse(responseFixture()));

    const response = await requestPlaceCandidateResolution(
      `  ${SUBMITTED_URL}  `,
      new AbortController().signal,
      request,
    );

    expect(response.schemaVersion).toBe('instagram-place-candidate-resolution.v3');
    expect(request).toHaveBeenCalledTimes(1);
    const [endpoint, init] = request.mock.calls[0]!;
    expect(endpoint).toBe(PLACE_CANDIDATE_RESOLUTION_ENDPOINT);
    expect(endpoint).toBe('/api/v2/place-candidate-resolutions');
    expect(init).toMatchObject({
      body: JSON.stringify({ url: SUBMITTED_URL }),
      cache: 'no-store',
      credentials: 'same-origin',
      method: 'POST',
      redirect: 'error',
    });
    const headers = new Headers(init?.headers);
    expect(headers.get('Accept')).toBe('application/json, application/problem+json');
    expect(headers.get('Content-Type')).toBe('application/json');
    expect(headers.get('X-PinPop-CSRF')).toBe('A'.repeat(43));
    expect(headers.has('Cookie')).toBe(false);
    expect(headers.has('Authorization')).toBe(false);
  });

  it.each([
    ['', 'URL_REQUIRED'],
    ['   ', 'URL_REQUIRED'],
    ['not-a-url', 'INVALID_URL'],
    ['http://www.instagram.com/p/Abcde12345/', 'INVALID_URL'],
  ])('rejects %j locally without a network call', async (rawUrl, displayKey) => {
    const request = vi.fn<typeof fetch>();

    await expect(
      requestPlaceCandidateResolution(rawUrl, new AbortController().signal, request),
    ).rejects.toMatchObject({ displayKey, kind: 'INPUT', retryable: false });
    expect(request).not.toHaveBeenCalled();
  });

  it('accepts the exact 4,096-byte request and rejects byte 4,097 before dispatch', async () => {
    const request = vi.fn<typeof fetch>(async () => jsonResponse(responseFixture()));

    await expect(
      requestPlaceCandidateResolution(
        urlAtEncodedBodySize(PLACE_CANDIDATE_RESOLUTION_REQUEST_MAX_BYTES),
        new AbortController().signal,
        request,
      ),
    ).resolves.toMatchObject({ status: 'READY' });
    await expect(
      requestPlaceCandidateResolution(
        urlAtEncodedBodySize(PLACE_CANDIDATE_RESOLUTION_REQUEST_MAX_BYTES + 1),
        new AbortController().signal,
        request,
      ),
    ).rejects.toMatchObject({ displayKey: 'REQUEST_TOO_LARGE', kind: 'INPUT', status: 413 });
    expect(request).toHaveBeenCalledTimes(1);
  });

  it.each([
    'application/json',
    'APPLICATION/JSON',
    'application/json; charset=UTF-8',
    'Application/Json; charset="utf-8"',
  ])('accepts the closed success media grammar: %s', async (contentType) => {
    await expect(
      requestPlaceCandidateResolution(SUBMITTED_URL, new AbortController().signal, async () =>
        jsonResponse(responseFixture(), 200, contentType),
      ),
    ).resolves.toMatchObject({ status: 'READY' });
  });

  it.each([
    null,
    'text/plain',
    'application/problem+json',
    'application/json;',
    'application/json, application/json',
    'application/json; charset=latin1',
    'application/json; charset=utf-8; charset=utf-8',
  ])('rejects an invalid success media grammar: %s', async (contentType) => {
    await expect(
      requestPlaceCandidateResolution(SUBMITTED_URL, new AbortController().signal, async () =>
        jsonResponse(responseFixture(), 200, contentType),
      ),
    ).rejects.toMatchObject({ kind: 'TRANSPORT', status: 200 });
  });

  it('admits only 400..599 problems and requires parsed problem status to equal HTTP status', async () => {
    await expect(
      requestPlaceCandidateResolution(SUBMITTED_URL, new AbortController().signal, async () =>
        jsonResponse(problem(400), 400, 'Application/Problem+Json; CHARSET=UTF-8'),
      ),
    ).rejects.toMatchObject({ displayKey: 'INVALID_REQUEST', kind: 'INPUT', status: 400 });

    for (const [httpStatus, bodyStatus] of [
      [400, 500],
      [500, 400],
    ] as const) {
      await expect(
        requestPlaceCandidateResolution(SUBMITTED_URL, new AbortController().signal, async () =>
          jsonResponse(problem(bodyStatus), httpStatus, 'application/problem+json'),
        ),
      ).rejects.toMatchObject({ displayKey: 'UNKNOWN_DIAGNOSTIC', kind: 'TRANSPORT' });
    }

    for (const response of [
      jsonResponse(responseFixture(), 201, 'application/json'),
      jsonResponse(problem(400), 399, 'application/problem+json'),
      jsonResponse(problem(400), 400, 'application/json'),
      jsonResponse(problem(400), 400, 'application/problem+json;'),
      jsonResponse(problem(400), 400, 'application/problem+json, application/problem+json'),
      jsonResponse(problem(400), 400, 'application/problem+json; charset=latin1'),
      jsonResponse(problem(400), 400, 'application/problem+json; charset=utf-8; version=1'),
    ]) {
      await expect(
        requestPlaceCandidateResolution(
          SUBMITTED_URL,
          new AbortController().signal,
          async () => response,
        ),
      ).rejects.toMatchObject({ kind: 'TRANSPORT', status: response.status });
    }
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
        code: 'SYNC_EXTRACTION_CONCURRENCY_LIMITED', retryable: true,
      }, 'SYNC_EXTRACTION_CONCURRENCY_LIMITED'],
      [{
        type: 'https://pinpop.example/problems/sync-extraction-admission',
        title: 'Sync extraction admission failed', status: 503,
        code: 'SYNC_EXTRACTION_DISABLED', retryable: false,
      }, 'SYNC_EXTRACTION_DISABLED'],
    ] as const;
    for (const [body, displayKey] of failures) {
      await expect(requestPlaceCandidateResolution(
        SUBMITTED_URL,
        new AbortController().signal,
        async () => jsonResponse(JSON.stringify(body), body.status, 'application/problem+json'),
      )).rejects.toMatchObject({ displayKey, status: body.status });
    }
  });

  it('rejects typed admission bodies whose status differs from HTTP', async () => {
    const body = {
      type: 'https://pinpop.example/problems/sync-extraction-admission',
      title: 'Sync extraction admission failed', status: 429,
      code: 'SYNC_EXTRACTION_USER_QUOTA_EXCEEDED', retryable: true,
    };
    await expect(requestPlaceCandidateResolution(
      SUBMITTED_URL, new AbortController().signal,
      async () => jsonResponse(JSON.stringify(body), 500, 'application/problem+json'),
    )).rejects.toMatchObject({
      displayKey: 'UNKNOWN_DIAGNOSTIC', kind: 'TRANSPORT', status: 500,
    });
  });

  it('ignores every exposed Content-Length value and admits by streamed bytes only', async () => {
    for (const contentLength of ['1', '999999999', 'abc', '1, 2']) {
      await expect(
        requestPlaceCandidateResolution(SUBMITTED_URL, new AbortController().signal, async () =>
          jsonResponse(responseFixture(), 200, 'application/json', {
            'Content-Length': contentLength,
          }),
        ),
      ).resolves.toMatchObject({ status: 'READY' });
    }
  });

  it('accepts exactly 524,288 streamed bytes and rejects the next byte', async () => {
    const fixture = responseFixture();
    const exact = `${fixture}${' '.repeat(
      PLACE_CANDIDATE_RESOLUTION_RESPONSE_MAX_BYTES - new TextEncoder().encode(fixture).byteLength,
    )}`;
    expect(new TextEncoder().encode(exact)).toHaveLength(
      PLACE_CANDIDATE_RESOLUTION_RESPONSE_MAX_BYTES,
    );

    await expect(
      requestPlaceCandidateResolution(SUBMITTED_URL, new AbortController().signal, async () =>
        jsonResponse(exact),
      ),
    ).resolves.toMatchObject({ status: 'READY' });
    await expect(
      requestPlaceCandidateResolution(SUBMITTED_URL, new AbortController().signal, async () =>
        jsonResponse(`${exact} `),
      ),
    ).rejects.toMatchObject({ kind: 'TRANSPORT' });
  });

  it('rejects redirected and non-exact final response URLs while tolerating injected empty URLs', async () => {
    vi.stubGlobal('window', { location: { href: 'https://web.pinpop.test/map' } });
    const exactUrl = `https://web.pinpop.test${PLACE_CANDIDATE_RESOLUTION_ENDPOINT}`;

    await expect(
      requestPlaceCandidateResolution(SUBMITTED_URL, new AbortController().signal, async () =>
        withTransportMetadata(jsonResponse(responseFixture()), { url: exactUrl }),
      ),
    ).resolves.toMatchObject({ status: 'READY' });
    for (const response of [
      withTransportMetadata(jsonResponse(responseFixture()), { redirected: true, url: exactUrl }),
      withTransportMetadata(jsonResponse(responseFixture()), {
        url: 'https://web.pinpop.test/api/v1/place-candidate-resolutions',
      }),
      withTransportMetadata(jsonResponse(responseFixture()), {
        url: 'https://backend.pinpop.test/api/v2/place-candidate-resolutions',
      }),
    ]) {
      await expect(
        requestPlaceCandidateResolution(
          SUBMITTED_URL,
          new AbortController().signal,
          async () => response,
        ),
      ).rejects.toMatchObject({ kind: 'TRANSPORT' });
    }
  });

  it('fails closed before commit for malformed transport, body, UTF-8, JSON and strict-v3 schema', async () => {
    const unknown = JSON.parse(responseFixture()) as Record<string, unknown>;
    unknown.future = true;
    const unpaired = JSON.parse(responseFixture()) as {
      sourcePresentation: { title: string | null };
    };
    unpaired.sourcePresentation.title = '\ud800';
    const interrupted = new Response(
      new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(new TextEncoder().encode('{'));
          controller.error(new Error('interrupted'));
        },
      }),
      { status: 200, headers: { 'Content-Type': 'application/json' } },
    );

    const requests: (typeof fetch)[] = [
      async () => Promise.reject(new TypeError('malformed response')),
      async () => jsonResponse(null),
      async () => interrupted,
      async () => jsonResponse(new Uint8Array([0xc3, 0x28])),
      async () => jsonResponse(`${responseFixture()} {}`),
      async () => jsonResponse(JSON.stringify(unknown)),
      async () => jsonResponse(JSON.stringify(unpaired)),
    ];
    for (const request of requests) {
      await expect(
        requestPlaceCandidateResolution(SUBMITTED_URL, new AbortController().signal, request),
      ).rejects.toBeInstanceOf(PlaceResolutionRequestError);
    }
  });

  it('enforces one 150,000ms deadline across a pending fetch and clears the timer', async () => {
    vi.useFakeTimers();
    expect(PLACE_CANDIDATE_RESOLUTION_DEADLINE_MS).toBe(150_000);
    let requestSignal: AbortSignal | undefined;
    const pending = requestPlaceCandidateResolution(
      SUBMITTED_URL,
      new AbortController().signal,
      async (_input, init) => {
        requestSignal = init?.signal as AbortSignal;
        return new Promise<Response>(() => undefined);
      },
    );
    const rejected = expect(pending).rejects.toMatchObject({
      kind: 'TRANSPORT',
      retryable: false,
    });

    await vi.advanceTimersByTimeAsync(149_999);
    expect(requestSignal?.aborted).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    await rejected;
    expect(requestSignal?.aborted).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('closes a slow body at the same deadline even if lifecycle abort follows expiry', async () => {
    vi.useFakeTimers();
    const lifecycle = new AbortController();
    const pending = requestPlaceCandidateResolution(SUBMITTED_URL, lifecycle.signal, async () =>
      jsonResponse(
        new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(new TextEncoder().encode('{'));
          },
        }),
      ),
    );
    const rejected = expect(pending).rejects.toMatchObject({
      kind: 'TRANSPORT',
      retryable: false,
    });

    vi.advanceTimersByTime(PLACE_CANDIDATE_RESOLUTION_DEADLINE_MS);
    lifecycle.abort();
    await rejected;
    expect(vi.getTimerCount()).toBe(0);
  });

  it('treats lifecycle abort as silent even during a pending body and cleans listener/timer state', async () => {
    vi.useFakeTimers();
    const lifecycle = new AbortController();
    const add = vi.spyOn(lifecycle.signal, 'addEventListener');
    const remove = vi.spyOn(lifecycle.signal, 'removeEventListener');
    const pending = requestPlaceCandidateResolution(SUBMITTED_URL, lifecycle.signal, async () =>
      jsonResponse(
        new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(new TextEncoder().encode('{'));
          },
        }),
      ),
    );
    const rejected = expect(pending).rejects.toMatchObject({ name: 'AbortError' });

    await Promise.resolve();
    lifecycle.abort();
    await rejected;
    expect(add).toHaveBeenCalledWith('abort', expect.any(Function), { once: true });
    expect(remove).toHaveBeenCalledWith('abort', expect.any(Function));
    expect(vi.getTimerCount()).toBe(0);
  });

  it('clears deadline and lifecycle listener after a strict success', async () => {
    vi.useFakeTimers();
    const lifecycle = new AbortController();
    const remove = vi.spyOn(lifecycle.signal, 'removeEventListener');

    await expect(
      requestPlaceCandidateResolution(SUBMITTED_URL, lifecycle.signal, async () =>
        jsonResponse(responseFixture()),
      ),
    ).resolves.toMatchObject({ status: 'READY' });
    expect(remove).toHaveBeenCalledWith('abort', expect.any(Function));
    expect(vi.getTimerCount()).toBe(0);
  });

  it('allows a body after 130 seconds but finishes before the 150-second total limit', async () => {
    vi.useFakeTimers();
    let stream!: ReadableStreamDefaultController<Uint8Array>;
    const pending = requestPlaceCandidateResolution(SUBMITTED_URL, new AbortController().signal, async () =>
      jsonResponse(new ReadableStream<Uint8Array>({ start(controller) { stream = controller; } })),
    );
    await vi.advanceTimersByTimeAsync(149_999);
    stream.enqueue(new TextEncoder().encode(responseFixture()));
    stream.close();
    await expect(pending).resolves.toMatchObject({ status: 'READY' });
    expect(vi.getTimerCount()).toBe(0);
  });

  it('does not restart the deadline when fetch finishes and body reading begins', async () => {
    vi.useFakeTimers();
    let finishFetch!: (response: Response) => void;
    let stream!: ReadableStreamDefaultController<Uint8Array>;
    const request = vi.fn<typeof fetch>(() => new Promise<Response>((resolve) => { finishFetch = resolve; }));
    const pending = requestPlaceCandidateResolution(SUBMITTED_URL, new AbortController().signal, request);
    const rejected = expect(pending).rejects.toMatchObject({ kind: 'TRANSPORT', retryable: false });
    await vi.advanceTimersByTimeAsync(140_000);
    finishFetch(jsonResponse(new ReadableStream<Uint8Array>({ start(controller) { stream = controller; } })));
    await vi.advanceTimersByTimeAsync(10_000);
    await rejected;
    expect(request.mock.calls[0]![1]!.signal!.aborted).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
    stream.enqueue(new TextEncoder().encode(responseFixture()));
    stream.close();
    await vi.advanceTimersByTimeAsync(0);
    expect(request).toHaveBeenCalledOnce();
  });

  it.each(['fetch', 'parse'] as const)('rejects late %s completion before the timer callback runs', async (phase) => {
    vi.useFakeTimers();
    const deadlineAt = Date.now() + 150_000;
    const fixture = responseFixture();
    if (phase === 'parse') {
      const parse = JSON.parse;
      vi.spyOn(JSON, 'parse').mockImplementation((...args: Parameters<typeof JSON.parse>) => {
        const result: unknown = parse(...args);
        vi.setSystemTime(deadlineAt);
        return result;
      });
    }
    const request = vi.fn<typeof fetch>(async () => {
      if (phase === 'fetch') vi.setSystemTime(deadlineAt);
      return jsonResponse(fixture);
    });
    await expect(requestPlaceCandidateResolution(
      SUBMITTED_URL, new AbortController().signal, request,
    )).rejects.toMatchObject({ kind: 'TRANSPORT', retryable: false });
    expect(request.mock.calls[0]![1]!.signal!.aborted).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
    expect(request).toHaveBeenCalledOnce();
  });
});

describe('Web place resolution latest-request coordinator', () => {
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
      firstFetch,
    );

    const second = coordinator.begin('https://www.instagram.com/p/Second123/');
    const secondResponse = await requestPlaceCandidateResolution(
      second.submittedUrl,
      second.signal,
      async () => jsonResponse(responseFixture()),
    );
    resolveFirst?.(jsonResponse(responseFixture()));
    await expect(firstResponse).rejects.toMatchObject({ name: 'AbortError' });

    expect(secondResponse.status).toBe('READY');
    expect(first.signal.aborted).toBe(true);
    expect(coordinator.canCommit(first.token)).toBe(false);
    expect(coordinator.canCommit(second.token)).toBe(true);
    expect(coordinator.getSubmittedUrl()).toBe(second.submittedUrl);
  });

  it('clears the request token, in-flight request and submitted URL on route-neutral cleanup', () => {
    const coordinator = createPlaceResolutionRequestCoordinator();
    const request = coordinator.begin('https://www.instagram.com/p/Cleanup123/');

    coordinator.invalidate();

    expect(request.signal.aborted).toBe(true);
    expect(coordinator.canCommit(request.token)).toBe(false);
    expect(coordinator.getSubmittedUrl()).toBeNull();
  });

  it('does not replace an active request when a new submission is locally invalid', () => {
    const coordinator = createPlaceResolutionRequestCoordinator();
    const active = coordinator.begin('https://www.instagram.com/p/Active123/');

    expect(() => coordinator.begin('not-a-url')).toThrow(PlaceResolutionRequestError);
    expect(active.signal.aborted).toBe(false);
    expect(coordinator.canCommit(active.token)).toBe(true);
  });
});
