import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthenticatedNativeSavedPlaceFavoriteRequester } from './request';
const CARD = '10000000-0000-4000-8000-000000000149';
const TOKEN = `pp_at_v1.${'A'.repeat(43)}`;
const KEY = '20000000-0000-4000-8000-000000000001';
const origin = 'https://api.pinpop.example';
function response(value: unknown, status = 200, headers: Record<string, string> = {}) {
  const body = JSON.stringify(value);
  return new Response(body, {
    status,
    headers: {
      'Content-Type': status === 200 ? 'application/json' : 'application/problem+json',
      'Content-Length': String(new TextEncoder().encode(body).byteLength),
      'Cache-Control': 'private, no-store, max-age=0',
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
      ...headers,
    },
  });
}
const favorite = (value = true, revision = 2) => ({
  schemaVersion: 'pinpop-saved-place-library-favorite.v1',
  cardId: CARD,
  favorite: value,
  revision,
});
const etag = `"pplc1.${CARD}.2"`;
afterEach(() => vi.useRealTimers());
describe('Native favorite owner-private transport', () => {
  it('uses the same canonical revision/body/key on Bearer PUT and never sends Web credentials', async () => {
    const fetch = vi.fn(async () => response(favorite(), 200, { ETag: etag }));
    const client = new AuthenticatedNativeSavedPlaceFavoriteRequester({ apiOrigin: origin, fetch });
    const result = await client.mutate(TOKEN, CARD, 1, true, KEY);
    expect(fetch).toHaveBeenCalledOnce();
    const [url, options] = fetch.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe(`${origin}/api/v2/saved-place-library/cards/${CARD}/favorite`);
    const headers = new Headers(options.headers);
    expect(headers.get('Authorization')).toBe(`Bearer ${TOKEN}`);
    expect(headers.get('If-Match')).toBe(`"pplc1.${CARD}.1"`);
    expect(headers.get('Idempotency-Key')).toBe(KEY);
    expect(headers.has('X-PinPop-CSRF')).toBe(false);
    expect(options).toMatchObject({
      credentials: 'omit',
      redirect: 'error',
      cache: 'no-store',
      method: 'PUT',
    });
    expect(JSON.parse(options.body as string)).toEqual({ favorite: true });
    expect(result).toEqual({ kind: 'success', value: favorite() });
  });
  it('rejects final URL, card/value echo, ETag and response framing failures conservatively', async () => {
    const candidates = [
      response({ ...favorite(), cardId: '10000000-0000-4000-8000-000000000150' }, 200, {
        ETag: etag,
      }),
      response(favorite(false), 200, { ETag: etag }),
      response(favorite(), 200, { ETag: 'W/"bad"' }),
      response(favorite(), 200, { ETag: etag, 'Cache-Control': 'public' }),
    ];
    for (const candidate of candidates) {
      const client = new AuthenticatedNativeSavedPlaceFavoriteRequester({
        apiOrigin: origin,
        fetch: async () => candidate,
      });
      expect(await client.mutate(TOKEN, CARD, 1, true, KEY)).toEqual({
        kind: 'transport',
        outcomeUnknown: true,
      });
    }
    const foreign = response(favorite(), 200, { ETag: etag });
    Object.defineProperty(foreign, 'url', { value: 'https://other.invalid/' });
    expect(
      await new AuthenticatedNativeSavedPlaceFavoriteRequester({
        apiOrigin: origin,
        fetch: async () => foreign,
      }).read(TOKEN, CARD),
    ).toEqual({ kind: 'transport', outcomeUnknown: false });
  });
  it.each(['fetch', 'body'])(
    'settles never-ending %s at 8,000 ms and aborts the Native request',
    async (where) => {
      vi.useFakeTimers();
      let signal: AbortSignal | undefined;
      const fetch = vi.fn(async (_url: string | URL | Request, options?: RequestInit) => {
        signal = options?.signal ?? undefined;
        if (where === 'fetch') return new Promise<Response>(() => undefined);
        return new Response(new ReadableStream({ start() {} }), {
          headers: { 'Content-Type': 'application/json' },
        });
      });
      const client = new AuthenticatedNativeSavedPlaceFavoriteRequester({
        apiOrigin: origin,
        fetch,
      });
      const pending = client.mutate(TOKEN, CARD, 1, true, KEY);
      await vi.advanceTimersByTimeAsync(7999);
      expect(signal?.aborted).toBe(false);
      await vi.advanceTimersByTimeAsync(1);
      expect(await pending).toEqual({ kind: 'transport', outcomeUnknown: true });
      expect(signal?.aborted).toBe(true);
      expect(vi.getTimerCount()).toBe(0);
    },
  );
  it('never sends a pre-aborted request or a token with a hostile format', async () => {
    const fetch = vi.fn();
    const client = new AuthenticatedNativeSavedPlaceFavoriteRequester({ apiOrigin: origin, fetch });
    const abort = new AbortController();
    abort.abort();
    expect(await client.read(TOKEN, CARD, abort.signal)).toEqual({
      kind: 'transport',
      outcomeUnknown: false,
    });
    await expect(client.read('invalid\r\nheader', CARD)).rejects.toThrow();
    expect(fetch).not.toHaveBeenCalled();
  });
});
