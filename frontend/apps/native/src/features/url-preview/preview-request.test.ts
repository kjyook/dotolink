import { describe, expect, it, vi } from 'vitest';

import {
  createPreviewRequestCoordinator,
  requestExtractionPreview,
  resolveNativePreviewEndpoint,
} from './preview-request';
import sourceDisabledFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-source-disabled.json?raw';
import unsupportedHostFixture from '../../../../../../backend/src/test/resources/url-preview/contract/problem-unsupported-host.json?raw';

const ACCESS_TOKEN = `pp_at_v1.${'A'.repeat(43)}`;
const NATIVE_API_ORIGIN = 'https://api.pinpop.test';
const NATIVE_ENDPOINT = 'https://api.pinpop.test/api/v1/extraction-previews';

describe('Native preview request transport', () => {
  it('rejects a missing or non-canonical access token before transport', async () => {
    const request = vi.fn(
      async () => new Response(sourceDisabledFixture),
    ) as unknown as typeof fetch;
    for (const token of [null, 'pp_at_v1.bad']) {
      await expect(
        requestExtractionPreview(
          'https://www.instagram.com/p/PinPop123/',
          new AbortController().signal,
          request,
          NATIVE_API_ORIGIN,
          token,
        ),
      ).rejects.toMatchObject({ displayKey: 'AUTH_REQUIRED', status: 401 });
    }
    expect(request).not.toHaveBeenCalled();
  });

  it('resolves an absolute Expo API base without allowing credentials or other schemes', () => {
    expect(resolveNativePreviewEndpoint(undefined)).toBeNull();
    expect(resolveNativePreviewEndpoint('https://api.pinpop.test')).toBe(
      'https://api.pinpop.test/api/v1/extraction-previews',
    );
    expect(resolveNativePreviewEndpoint('https://api.pinpop.test/runtime/')).toBeNull();
    expect(resolveNativePreviewEndpoint('http://api.pinpop.test')).toBeNull();
    expect(resolveNativePreviewEndpoint('http://127.0.0.1:8080')).toBe(
      'http://127.0.0.1:8080/api/v1/extraction-previews',
    );
    expect(resolveNativePreviewEndpoint('file:///tmp/provider')).toBeNull();
    expect(resolveNativePreviewEndpoint('https://user:secret@api.pinpop.test')).toBeNull();
  });

  it('never attaches the bearer token to an endpoint outside the approved API origin contract', async () => {
    const request = vi.fn(async () => new Response(sourceDisabledFixture)) as unknown as typeof fetch;

    await expect(
      requestExtractionPreview(
        'https://www.instagram.com/p/PinPop123/',
        new AbortController().signal,
        request,
        'https://attacker.example/api/v1/extraction-previews',
        ACCESS_TOKEN,
      ),
    ).rejects.toMatchObject({ displayKey: 'MISSING_CONFIGURATION' });
    expect(request).not.toHaveBeenCalled();
  });

  it('posts the raw URL only in the JSON body and never in the endpoint', async () => {
    const rawUrl = ' https://www.instagram.com/reel/PinPop123/?private=value ';
    let capturedEndpoint: unknown = null;
    let capturedInit: RequestInit | undefined;
    const request: typeof fetch = async (input, init) => {
      capturedEndpoint = input;
      capturedInit = init;
      return new Response(sourceDisabledFixture, {
        headers: { 'Content-Type': 'application/json' },
        status: 200,
      });
    };

    const response = await requestExtractionPreview(
      rawUrl,
      new AbortController().signal,
      request,
      NATIVE_API_ORIGIN,
      ACCESS_TOKEN,
    );

    expect(capturedInit?.credentials).toBe('omit');
    expect(capturedInit?.redirect).toBe('error');
    expect((capturedInit?.headers as Record<string, string>).Authorization).toBe(
      `Bearer ${ACCESS_TOKEN}`,
    );

    expect(response.acquisition.status).toBe('DISABLED');
    expect(capturedEndpoint).toBe(NATIVE_ENDPOINT);
    expect(String(capturedEndpoint)).not.toContain('PinPop123');
    expect(capturedInit?.cache).toBe('no-store');
    expect(capturedInit?.method).toBe('POST');
    expect(capturedInit?.body).toBe(JSON.stringify({ url: rawUrl }));
  });

  it('uses only the sanitized problem code for a failed request', async () => {
    const request: typeof fetch = async () =>
      new Response(unsupportedHostFixture, {
        headers: { 'Content-Type': 'application/problem+json' },
        status: 400,
      });

    await expect(
      requestExtractionPreview(
        'https://instagram.example/private',
        new AbortController().signal,
        request,
        NATIVE_API_ORIGIN,
        ACCESS_TOKEN,
      ),
    ).rejects.toMatchObject({
      displayKey: 'UNSUPPORTED_HOST',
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
          code: 'SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED',
          retryable: true,
        },
        'SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED',
      ],
      [
        {
          type: 'https://pinpop.example/problems/sync-extraction-admission',
          title: 'Sync extraction admission failed',
          status: 503,
          code: 'SYNC_EXTRACTION_CAPACITY_UNAVAILABLE',
          retryable: true,
        },
        'SYNC_EXTRACTION_CAPACITY_UNAVAILABLE',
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
          NATIVE_API_ORIGIN,
          ACCESS_TOKEN,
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
      new Response(sourceDisabledFixture, {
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
          NATIVE_API_ORIGIN,
          ACCESS_TOKEN,
        ),
      ).rejects.toMatchObject({ displayKey: 'UNKNOWN_DIAGNOSTIC', status: response.status });
    }
  });

  it.each([
    { redirected: true, url: '' },
    { redirected: false, url: 'https://attacker.example/api/v1/extraction-previews' },
  ])('rejects redirected or final-URL-mismatched responses', async (metadata) => {
    const request: typeof fetch = async () => {
      const response = new Response(sourceDisabledFixture, { status: 200 });
      Object.defineProperty(response, 'redirected', { value: metadata.redirected });
      Object.defineProperty(response, 'url', { value: metadata.url });
      return response;
    };
    await expect(
      requestExtractionPreview(
        'https://www.instagram.com/p/PinPop123/',
        new AbortController().signal,
        request,
        NATIVE_API_ORIGIN,
        ACCESS_TOKEN,
      ),
    ).rejects.toMatchObject({ displayKey: 'UNKNOWN_DIAGNOSTIC' });
  });
});

describe('Native preview latest-request coordinator', () => {
  it('aborts and invalidates the previous request on every new submit', () => {
    const coordinator = createPreviewRequestCoordinator();
    const first = coordinator.begin();
    const second = coordinator.begin();

    expect(first.signal.aborted).toBe(true);
    expect(coordinator.canCommit(first.token)).toBe(false);
    expect(second.signal.aborted).toBe(false);
    expect(coordinator.canCommit(second.token)).toBe(true);
  });

  it('blocks late commits after mode change, close or URL change', () => {
    const coordinator = createPreviewRequestCoordinator();
    const request = coordinator.begin();

    coordinator.invalidate();

    expect(request.signal.aborted).toBe(true);
    expect(coordinator.canCommit(request.token)).toBe(false);
  });
});
