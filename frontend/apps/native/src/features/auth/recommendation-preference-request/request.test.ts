import { afterEach, expect, it, vi } from 'vitest';
import { normalizeNativePreference, parseNativePreference, validNativePreference } from './contract';
import { AuthenticatedNativePreferenceRequester, NATIVE_PREFERENCE_DEADLINE_MS } from './request';

const token = 'pp_at_v1.' + 'A'.repeat(43), signal = () => new AbortController().signal;
const json = (value: unknown, status = 200, headers: Record<string, string> = {}) => new Response(JSON.stringify(value), {
  status, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', ...headers },
});
const subject = (fetch: (...args: Parameters<typeof globalThis.fetch>) => Promise<Response>) => new AuthenticatedNativePreferenceRequester({ apiOrigin: 'https://api.pinpop.test', fetch: fetch as typeof globalThis.fetch });
afterEach(() => vi.useRealTimers());

it('uses exact GET/PUT, bearer, no-store, no key and no request body on reads', async () => {
  const fetch = vi.fn<typeof globalThis.fetch>().mockResolvedValueOnce(json({ preferenceText: '' })).mockResolvedValueOnce(json({ preferenceText: '조용한 전시 🌰' }));
  const requester = subject(fetch), dispatched = vi.fn();
  expect(await requester.request(token, { kind: 'read' }, signal())).toEqual({ kind: 'success', preferenceText: '' });
  expect(await requester.request(token, { kind: 'write', preferenceText: ' 조용한 전시 🌰\n' }, signal(), dispatched)).toEqual({ kind: 'success', preferenceText: '조용한 전시 🌰' });
  expect(fetch.mock.calls[0]![0]).toBe('https://api.pinpop.test/api/v1/recommendation-preferences');
  expect(fetch.mock.calls[0]![1]).toMatchObject({ method: 'GET', cache: 'no-store', credentials: 'omit', redirect: 'error' });
  expect(fetch.mock.calls[0]![1]).not.toHaveProperty('body');
  expect(JSON.parse(String(fetch.mock.calls[1]![1]!.body))).toEqual({ preferenceText: '조용한 전시 🌰' });
  const headers = new Headers(fetch.mock.calls[1]![1]!.headers);
  expect(headers.get('Authorization')).toBe('Bearer ' + token); expect(headers.has('Idempotency-Key')).toBe(false);
  expect(dispatched).toHaveBeenCalledOnce();
});

it('matches Java strip, validates Unicode scalars and counts emoji as one code point', async () => {
  expect(normalizeNativePreference('\u001c\u2000 산책 \u3000')).toBe('산책');
  expect(normalizeNativePreference('\u00a0\u2007\u202f')).toBe('\u00a0\u2007\u202f');
  expect(validNativePreference('🌰'.repeat(500))).toBe(true);
  expect(parseNativePreference({ preferenceText: '' })).toBe('');
  const fetch = vi.fn<typeof globalThis.fetch>();
  for (const preferenceText of ['', ' \t\n', '🌰'.repeat(501), '\u0000', '\ud800', '\udc00']) {
    expect(await subject(fetch).request(token, { kind: 'write', preferenceText }, signal())).toEqual({ kind: 'invalid' });
  }
  expect(fetch).not.toHaveBeenCalled();
});

it.each([{ preferenceText: 1 }, { preferenceText: null }, { preferenceText: '\ud800' }, { preferenceText: '\u0000' },
  { preferenceText: '🌰'.repeat(501) }, { preferenceText: 'ok', extra: true }, {}, []])('rejects malformed successful response %j and marks dispatched PUT unknown', async value => {
  const fetch = vi.fn<typeof globalThis.fetch>(async () => json(value));
  expect(await subject(fetch).request(token, { kind: 'read' }, signal())).toMatchObject({ kind: 'transport', outcomeUnknown: false });
  expect(await subject(fetch).request(token, { kind: 'write', preferenceText: '작성 내용' }, signal())).toMatchObject({ kind: 'transport', outcomeUnknown: true });
  expect(fetch).toHaveBeenCalledTimes(2);
});

it.each(['headers', 'large', 'utf8', 'mismatch', 'redirect'] as const)('fails closed for %s without replaying the PUT', async mode => {
  const fetch = vi.fn<typeof globalThis.fetch>(async () => {
    if (mode === 'large') return new Response(new ReadableStream({ start(c) { c.enqueue(new Uint8Array(8_193)); c.close(); } }), { headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } });
    if (mode === 'utf8') return new Response(new Uint8Array([0xc3, 0x28]), { headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } });
    const response = json({ preferenceText: mode === 'mismatch' ? '다른 문장' : '작성 내용' }, 200, mode === 'headers' ? { 'Cache-Control': 'public' } : {});
    if (mode === 'redirect') Object.defineProperty(response, 'url', { value: 'https://other.test/' });
    return response;
  });
  expect(await subject(fetch).request(token, { kind: 'write', preferenceText: '작성 내용' }, signal())).toMatchObject({ kind: 'transport', outcomeUnknown: true });
  expect(fetch).toHaveBeenCalledOnce();
});

it.each([400, 413, 503, 500])('distinguishes definitive rejection from uncertain %s and performs no automatic retry', async status => {
  const fetch = vi.fn<typeof globalThis.fetch>(async () => json({ code: status === 400 ? 'RECOMMENDATION_INVALID_REQUEST' : status === 413 ? 'RECOMMENDATION_REQUEST_TOO_LARGE' : 'RECOMMENDATION_UNAVAILABLE', retryable: status >= 500 }, status));
  const result = await subject(fetch).request(token, { kind: 'write', preferenceText: '산책' }, signal());
  expect(result).toMatchObject(status < 500 ? { kind: 'invalid' } : { outcomeUnknown: true });
  expect(fetch).toHaveBeenCalledOnce();
});

it('bounds the entire fetch and late body, with before/after-dispatch abort semantics', async () => {
  vi.useFakeTimers();
  const before = new AbortController(); before.abort(); const fetch = vi.fn<typeof globalThis.fetch>();
  expect(await subject(fetch).request(token, { kind: 'write', preferenceText: '산책' }, before.signal)).toMatchObject({ outcomeUnknown: false });
  expect(fetch).not.toHaveBeenCalled();
  let close!: () => void;
  fetch.mockResolvedValue(new Response(new ReadableStream({ start(c) { close = () => { try { c.close(); } catch { /* cancelled */ } }; } }), { headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } }));
  const pending = subject(fetch).request(token, { kind: 'write', preferenceText: '산책' }, signal());
  await vi.advanceTimersByTimeAsync(NATIVE_PREFERENCE_DEADLINE_MS);
  expect(await pending).toEqual({ kind: 'transport', reason: 'timeout', outcomeUnknown: true }); close();
  expect(fetch).toHaveBeenCalledOnce();
  const abort = new AbortController();
  fetch.mockImplementation(() => new Promise(() => undefined));
  const cancelled = subject(fetch).request(token, { kind: 'write', preferenceText: '산책' }, abort.signal); abort.abort();
  expect(await cancelled).toMatchObject({ kind: 'transport', reason: 'aborted', outcomeUnknown: true });
});
