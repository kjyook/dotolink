import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  PLACE_IMAGES_MAX_BYTES,
  PLACE_IMAGES_PATH,
  PLACE_IMAGES_REQUEST_DEADLINE_MS,
} from '@pinpop/shared/place-images';
import {
  imageTestApiOrigin,
  imageTestOrigin,
  imageTestId,
  imageTestResponse,
  imageTestValue,
  imageTestAuthProblem,
} from './place-images-test-fixtures';
import { WebPlaceImagesRequester } from './place-images-request';
const CSRF = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA';
const create = (
  fetch: typeof globalThis.fetch,
  overrides: Partial<ConstructorParameters<typeof WebPlaceImagesRequester>[0]> = {},
) =>
  new WebPlaceImagesRequester({
    fetch,
    origin: () => imageTestApiOrigin,
    cookieHeader: () => `__Host-pinpop_csrf=${CSRF}`,
    recoverSession: async () => undefined,
    rebindCsrf: async () => undefined,
    ...overrides,
  });
const request = (fetch: typeof globalThis.fetch, ids: readonly string[], signal?: AbortSignal) =>
  create(fetch).request(ids, imageTestOrigin, signal);
const ids = [imageTestId(1), imageTestId(2)];
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});
describe('web bounded place images requester', () => {
  it('uses one private POST for the page and accepts only the strict own-origin projection', async () => {
    const fetch = vi
      .fn<typeof globalThis.fetch>()
      .mockResolvedValue(imageTestResponse(imageTestValue(ids)));
    expect(await request(fetch, ids)).toEqual({ kind: 'success', response: imageTestValue(ids) });
    expect(fetch).toHaveBeenCalledOnce();
    const [url, init] = fetch.mock.calls[0]!;
    expect(url).toBe(PLACE_IMAGES_PATH);
    expect(init).toMatchObject({
      method: 'POST',
      credentials: 'same-origin',
      cache: 'no-store',
      redirect: 'error',
    });
    expect(JSON.parse(String(init?.body))).toEqual({ cardIds: ids });
    const headers = new Headers(init?.headers);
    expect(headers.get('X-PinPop-CSRF')).toBe(CSRF);
    expect(headers.has('Authorization')).toBe(false);
    expect(headers.get('X-User-Id')).toBeNull();
  });
  it.each(['unknown-field', 'foreign-image', 'wrong-card', 'redirect', 'html', 'oversized'])(
    'keeps %s local to the photo fallback',
    async (kind) => {
      const value = imageTestValue(ids);
      let response = imageTestResponse(value);
      if (kind === 'unknown-field')
        response = imageTestResponse({ ...value, rawUrl: 'synthetic-signed-sentinel' });
      if (kind === 'foreign-image') {
        value.items[0]!.images[0]!.url = 'https://foreign.test/private';
        response = imageTestResponse(value);
      }
      if (kind === 'wrong-card')
        response = imageTestResponse(imageTestValue([imageTestId(3), ids[1]!]));
      if (kind === 'redirect')
        Object.defineProperty(response, 'url', { value: 'https://foreign.test/query' });
      if (kind === 'html') response = imageTestResponse(value, 200, 'text/html');
      if (kind === 'oversized')
        response.headers.set('Content-Length', String(PLACE_IMAGES_MAX_BYTES.response + 1));
      const fetch = vi.fn<typeof globalThis.fetch>().mockResolvedValue(response);
      expect(await request(fetch, ids)).toEqual({ kind: 'unavailable' });
      expect(fetch).toHaveBeenCalledOnce();
    },
  );
  it('rejects invalid local IDs before any network request', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>();
    for (const invalid of [
      [],
      [ids[0]!, ids[0]!],
      ['bad'],
      Array.from({ length: 51 }, (_, i) => imageTestId(i + 1)),
    ])
      expect(await request(fetch, invalid)).toEqual({ kind: 'unavailable' });
    expect(fetch).not.toHaveBeenCalled();
  });
  it('bounds streaming bodies without trusting Content-Length and cancels them', async () => {
    const cancel = vi.fn();
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array(PLACE_IMAGES_MAX_BYTES.response + 1));
      },
      cancel,
    });
    const response = new Response(stream, { headers: { 'Content-Type': 'application/json' } });
    Object.defineProperty(response, 'url', { value: imageTestApiOrigin + PLACE_IMAGES_PATH });
    expect(
      await request(vi.fn<typeof globalThis.fetch>().mockResolvedValue(response), ids),
    ).toEqual({ kind: 'unavailable' });
    expect(cancel).toHaveBeenCalledOnce();
  });
  it('supports a non-stream response but still caps decoded bytes', async () => {
    for (const large of [false, true]) {
      const response = imageTestResponse(imageTestValue(ids));
      Object.defineProperty(response, 'body', { value: null });
      const bytes = large
        ? new Uint8Array(PLACE_IMAGES_MAX_BYTES.response + 1)
        : new TextEncoder().encode(JSON.stringify(imageTestValue(ids)));
      response.arrayBuffer = async () => bytes.buffer;
      expect(
        (await request(vi.fn<typeof globalThis.fetch>().mockResolvedValue(response), ids)).kind,
      ).toBe(large ? 'unavailable' : 'success');
    }
  });
  it('finishes on timeout and cancellation even when transport never settles', async () => {
    vi.useFakeTimers();
    const fetch = vi.fn<typeof globalThis.fetch>(() => new Promise(() => undefined));
    const pending = request(fetch, ids);
    await vi.advanceTimersByTimeAsync(PLACE_IMAGES_REQUEST_DEADLINE_MS);
    expect(await pending).toEqual({ kind: 'unavailable' });
    expect(fetch.mock.calls[0]![1]!.signal!.aborted).toBe(true);
    const controller = new AbortController();
    const cancelled = request(fetch, ids, controller.signal);
    controller.abort();
    expect(await cancelled).toEqual({ kind: 'unavailable' });
    expect(fetch).toHaveBeenCalledOnce();
  });
  it('handles unsupported/503 as optional availability without auth recovery', async () => {
    for (const response of [
      imageTestResponse({}, 404),
      imageTestResponse(
        {
          type: 'https://pinpop.example/problems/place-images',
          title: 'Place image query failed',
          status: 503,
          code: 'PLACE_IMAGES_UNAVAILABLE',
          retryable: true,
        },
        503,
      ),
    ])
      expect(
        await request(vi.fn<typeof globalThis.fetch>().mockResolvedValue(response), ids),
      ).toEqual({ kind: 'unavailable' });
  });
  it('recovers session and CSRF at most once without changing the batch', async () => {
    const recoverSession = vi.fn(async () => undefined),
      rebindCsrf = vi.fn(async () => undefined);
    const fetch = vi
      .fn<typeof globalThis.fetch>()
      .mockResolvedValueOnce(imageTestResponse(imageTestAuthProblem(), 401))
      .mockResolvedValueOnce(imageTestResponse(imageTestAuthProblem('AUTH_CSRF_INVALID', 403), 403))
      .mockResolvedValue(imageTestResponse(imageTestValue(ids)));
    expect(
      (await create(fetch, { recoverSession, rebindCsrf }).request(ids, imageTestOrigin)).kind,
    ).toBe('success');
    expect(fetch).toHaveBeenCalledTimes(3);
    expect(recoverSession).toHaveBeenCalledOnce();
    expect(rebindCsrf).toHaveBeenCalledOnce();
    expect(new Set(fetch.mock.calls.map((call) => call[1]?.body)).size).toBe(1);
  });
  it('stops recurring 401 and bounds a hung auth recovery', async () => {
    const recoverSession = vi.fn(async () => undefined);
    const fetch = vi
      .fn<typeof globalThis.fetch>()
      .mockImplementation(async () => imageTestResponse(imageTestAuthProblem(), 401));
    expect((await create(fetch, { recoverSession }).request(ids, imageTestOrigin)).kind).toBe(
      'auth-problem',
    );
    expect(recoverSession).toHaveBeenCalledOnce();
    expect(fetch).toHaveBeenCalledTimes(2);
    vi.useFakeTimers();
    const pending = create(fetch, { recoverSession: () => new Promise(() => undefined) }).request(
      ids,
      imageTestOrigin,
    );
    await vi.advanceTimersByTimeAsync(PLACE_IMAGES_REQUEST_DEADLINE_MS);
    expect(await pending).toEqual({ kind: 'unavailable' });
  });
});
