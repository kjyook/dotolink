import { readFileSync } from 'node:fs';

import { beforeEach, describe, expect, it, vi } from 'vitest';

import { createPreviewRequestCoordinator, requestExtractionPreview } from './preview-request';

function contractFixture(name: string): string {
  return readFileSync(
    new URL(
      `../../../../../../backend/src/test/resources/url-preview/contract/${name}`,
      import.meta.url,
    ),
    'utf8',
  );
}

describe('Web preview request transport', () => {
  beforeEach(() => {
    vi.stubGlobal('document', { cookie: `__Host-pinpop_csrf=${'A'.repeat(43)}` });
  });
  it('posts the raw URL only in the JSON body and never in the endpoint or cache key', async () => {
    const rawUrl = ' https://www.instagram.com/reel/PinPop123/?utm_source=private ';
    let captured: Parameters<typeof fetch> | null = null;
    const request: typeof fetch = async (...parameters) => {
      captured = parameters;
      return new Response(contractFixture('preview-response-source-disabled.json'), {
        headers: { 'Content-Type': 'application/json' },
        status: 200,
      });
    };

    const response = await requestExtractionPreview(rawUrl, new AbortController().signal, request);

    expect(response.acquisition.status).toBe('DISABLED');
    expect(captured).not.toBeNull();
    const [endpoint, init] = captured!;
    expect(endpoint).toBe('/api/v1/extraction-previews');
    expect(String(endpoint)).not.toContain('PinPop123');
    expect(init?.cache).toBe('no-store');
    expect(init?.method).toBe('POST');
    expect(init?.credentials).toBe('same-origin');
    expect(init?.redirect).toBe('error');
    expect(new Headers(init?.headers).get('X-PinPop-CSRF')).toBe('A'.repeat(43));
    expect(init?.body).toBe(JSON.stringify({ url: rawUrl }));
  });

  it.each([
    { redirected: true, url: '' },
    { redirected: false, url: 'https://attacker.example/api/v1/extraction-previews' },
  ])('rejects redirected or final-URL-mismatched responses', async (metadata) => {
    const request: typeof fetch = async () => {
      const response = new Response(contractFixture('preview-response-source-disabled.json'), {
        headers: { 'Content-Type': 'application/json' },
        status: 200,
      });
      Object.defineProperty(response, 'redirected', { value: metadata.redirected });
      Object.defineProperty(response, 'url', { value: metadata.url });
      return response;
    };
    await expect(
      requestExtractionPreview(
        'https://www.instagram.com/p/PinPop123/',
        new AbortController().signal,
        request,
      ),
    ).rejects.toMatchObject({ displayKey: 'UNKNOWN_DIAGNOSTIC' });
  });

  it('uses only the sanitized problem code for a failed request', async () => {
    const request: typeof fetch = async () =>
      new Response(contractFixture('problem-unsupported-host.json'), {
        headers: { 'Content-Type': 'application/problem+json' },
        status: 400,
      });

    await expect(
      requestExtractionPreview(
        'https://instagram.example/private',
        new AbortController().signal,
        request,
      ),
    ).rejects.toMatchObject({
      displayKey: 'UNSUPPORTED_HOST',
      retryable: false,
      status: 400,
    });
  });

  it('distinguishes an authentication rejection from quota and service failures', async () => {
    const failures = [
      [
        {
          type: 'https://pinpop.example/problems/auth',
          title: 'Authentication request failed',
          status: 401,
          code: 'AUTH_ACCESS_MISSING',
          retryable: true,
        },
        'AUTH_REQUIRED',
      ],
      [
        {
          type: 'https://pinpop.example/problems/sync-extraction-admission',
          title: 'Sync extraction admission failed',
          status: 429,
          code: 'SYNC_EXTRACTION_USER_QUOTA_EXCEEDED',
          retryable: true,
        },
        'SYNC_EXTRACTION_USER_QUOTA_EXCEEDED',
      ],
      [
        {
          type: 'https://pinpop.example/problems/sync-extraction-admission',
          title: 'Sync extraction admission failed',
          status: 503,
          code: 'SYNC_EXTRACTION_DISABLED',
          retryable: false,
        },
        'SYNC_EXTRACTION_DISABLED',
      ],
    ] as const;

    for (const [body, displayKey] of failures) {
      const request: typeof fetch = async () =>
        new Response(JSON.stringify(body), {
          headers: { 'Content-Type': 'application/problem+json' },
          status: body.status,
        });
      await expect(
        requestExtractionPreview(
          'https://www.instagram.com/p/PinPop123/',
          new AbortController().signal,
          request,
        ),
      ).rejects.toMatchObject({ displayKey, retryable: body.retryable, status: body.status });
    }
  });

  it('rejects HTTP/body status drift and non-200 success responses', async () => {
    const body = {
      type: 'https://pinpop.example/problems/sync-extraction-admission',
      title: 'Sync extraction admission failed',
      status: 429,
      code: 'SYNC_EXTRACTION_USER_QUOTA_EXCEEDED',
      retryable: true,
    };
    const responses = [
      new Response(JSON.stringify(body), {
        headers: { 'Content-Type': 'application/problem+json' },
        status: 500,
      }),
      new Response(contractFixture('preview-response-source-disabled.json'), {
        headers: { 'Content-Type': 'application/json' },
        status: 201,
      }),
    ];
    for (const response of responses) {
      await expect(
        requestExtractionPreview(
          'https://www.instagram.com/p/PinPop123/',
          new AbortController().signal,
          async () => response,
        ),
      ).rejects.toMatchObject({ displayKey: 'UNKNOWN_DIAGNOSTIC', status: response.status });
    }
  });

  it('fails closed when a successful response violates the public contract', async () => {
    const request: typeof fetch = async () => new Response('{"unexpected":true}', { status: 200 });

    await expect(
      requestExtractionPreview(
        'https://www.instagram.com/reel/PinPop123/',
        new AbortController().signal,
        request,
      ),
    ).rejects.toMatchObject({
      displayKey: 'UNKNOWN_DIAGNOSTIC',
      status: 200,
    });
  });
});

describe('Web preview latest-request coordinator', () => {
  it('aborts and invalidates the previous request on every new submit', () => {
    const coordinator = createPreviewRequestCoordinator();
    const first = coordinator.begin();
    const second = coordinator.begin();

    expect(first.signal.aborted).toBe(true);
    expect(coordinator.canCommit(first.token)).toBe(false);
    expect(second.signal.aborted).toBe(false);
    expect(coordinator.canCommit(second.token)).toBe(true);
  });

  it('blocks late commits after close, change URL or route cleanup', () => {
    const coordinator = createPreviewRequestCoordinator();
    const request = coordinator.begin();

    coordinator.invalidate();

    expect(request.signal.aborted).toBe(true);
    expect(coordinator.canCommit(request.token)).toBe(false);
  });
});
