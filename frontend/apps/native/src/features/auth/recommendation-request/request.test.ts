import { afterEach, describe, expect, it, vi } from 'vitest';
import { parseNativeRecommendation, recommendationRetryAt, validateNativeRecommendationInput, type NativeRecommendationInput } from './contract';
import { AuthenticatedNativeRecommendationRequester, NATIVE_RECOMMENDATION_DEADLINE_MS } from './request';

export const recommendationInput: NativeRecommendationInput = { scope: 'MY_PLACES', query: ' 조용한 오후 ', region: ' 성수 ', category: 'CAFE' };
export const recommendationItem = { placeId: '10000000-0000-4000-8000-000000000001', cardId: '20000000-0000-4000-8000-000000000001', placeName: '작은 카페', address: null, reason: '조용한 오후를 보내기 좋아요.' };
const ready = { status: 'READY', scope: 'MY_PLACES', mode: 'COURSE', method: 'AI', items: [recommendationItem] };
const token = 'pp_at_v1.' + 'A'.repeat(43);
const response = (value: unknown, status = 200, headers = {}) => new Response(JSON.stringify(value), { status, headers: { 'Content-Type': 'application/json;charset=UTF-8', ...headers } });
const subject = (transport: (...args: Parameters<typeof fetch>) => Promise<Response>) => new AuthenticatedNativeRecommendationRequester({ apiOrigin: 'https://api.pinpop.test', fetch: transport as typeof fetch, now: () => 1_000 });
afterEach(() => vi.useRealTimers());

describe('recommendation wire contract', () => {
  it.each(['MY_PLACES', 'ALL_PLACES'] as const)('uses the existing %s endpoint without course headers or content-length requirements', async scope => {
    const transport = vi.fn<typeof fetch>(async () => response({ ...ready, scope }));
    const result = await subject(transport).request(token, { ...recommendationInput, scope }, new AbortController().signal);
    expect(result).toEqual({ kind: 'success', value: { ...ready, scope } });
    expect(transport).toHaveBeenCalledOnce();
    const [url, init] = transport.mock.calls[0]!;
    expect(url).toBe('https://api.pinpop.test/api/v1/recommendations/' + (scope === 'MY_PLACES' ? 'my-places' : 'places'));
    expect(JSON.parse(init!.body as string)).toEqual({ query: '조용한 오후', region: '성수', category: 'CAFE', mode: 'COURSE' });
    expect(init).toMatchObject({ credentials: 'omit', redirect: 'error', cache: 'no-store', method: 'POST' });
    expect(new Headers(init!.headers).get('Authorization')).toBe('Bearer ' + token);
    expect(new Headers(init!.headers).get('Idempotency-Key')).toBeNull();
  });

  it('counts code points, trims inputs and rejects malformed Unicode and enums before dispatch', async () => {
    expect(validateNativeRecommendationInput({ ...recommendationInput, query: '🌰'.repeat(500), region: '한'.repeat(80), category: 'OTHER' }).valid).toBe(true);
    expect(validateNativeRecommendationInput({ ...recommendationInput, query: '' }).valid).toBe(true);
    expect(validateNativeRecommendationInput({ ...recommendationInput, query: ' ' }).valid).toBe(true);
    const transport = vi.fn<typeof fetch>();
    for (const invalid of [{ query: '🌰'.repeat(501) }, { region: 'a'.repeat(81) },
      { query: '\u0000' }, { query: '\ud800' }, { region: '\udc00' }, { category: 'UNKNOWN' }, { scope: 'ANY' }]) {
      expect((await subject(transport).request(token, { ...recommendationInput, ...invalid } as NativeRecommendationInput, new AbortController().signal)).kind).toBe('invalid');
    }
    expect(transport).not.toHaveBeenCalled();
  });

  it('accepts EMPTY and 1/2/3 results with nullable addresses and card links without padding or identity substitution', () => {
    expect(parseNativeRecommendation({ status: 'EMPTY', scope: 'MY_PLACES', mode: 'COURSE', items: [] }, 'MY_PLACES').status).toBe('EMPTY');
    for (const count of [1, 2, 3]) {
      const items = Array.from({ length: count }, (_, i) => ({ ...recommendationItem, placeId: recommendationItem.placeId.slice(0, -1) + (i + 1), cardId: i ? null : recommendationItem.cardId }));
      const value = parseNativeRecommendation({ ...ready, method: 'SIMILARITY', items }, 'MY_PLACES');
      expect(value.items).toEqual(items);
      expect(Object.isFrozen(value.items)).toBe(true);
    }
    const duplicateCards = [recommendationItem, { ...recommendationItem, placeId: recommendationItem.placeId.slice(0, -1) + '2' }];
    expect(parseNativeRecommendation({ ...ready, items: duplicateCards }, 'MY_PLACES').items).toHaveLength(2);
  });

  it.each([
    { scope: 'ALL_PLACES' }, { mode: 'PLACE' }, { status: 'OTHER' }, { method: 'OTHER' }, { items: [] },
    { items: [recommendationItem, recommendationItem] }, { items: [recommendationItem, recommendationItem, recommendationItem, recommendationItem] },
    ...[{ placeId: 'provider-1' }, { cardId: '123' }, { cardId: undefined }, { placeName: ' ' }, { address: 3 },
      { reason: '' }, { reason: '🌰'.repeat(201) }, { reason: '\udc00' }, { placeName: 'bad\u0000' }].map(patch => ({ items: [{ ...recommendationItem, ...patch }] })),
  ])('rejects malformed response %j as a whole', patch => {
    expect(() => parseNativeRecommendation({ ...ready, ...patch }, 'MY_PLACES')).toThrow();
  });

  it.each([
    [400, 'RECOMMENDATION_INVALID_REQUEST', false, 'invalid'], [413, 'RECOMMENDATION_REQUEST_TOO_LARGE', false, 'invalid'],
    [503, 'RECOMMENDATION_UNAVAILABLE', true, 'unavailable'],
    ...['SYNC_EXTRACTION_USER_QUOTA_EXCEEDED', 'SYNC_EXTRACTION_CONCURRENCY_LIMITED', 'SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED'].map(code => [429, code, true, 'limited']),
  ])('classifies ordinary JSON %s/%s without retrying', async (status, code, retryable, kind) => {
    const transport = vi.fn<typeof fetch>(async () => response({ code, retryable }, status as number, { 'Retry-After': '60' }));
    expect(await subject(transport).request(token, recommendationInput, new AbortController().signal)).toMatchObject({ kind });
    expect(transport).toHaveBeenCalledOnce();
  });

  it('parses only valid Retry-After delta or HTTP dates without invented delays', () => {
    expect(recommendationRetryAt('60', 1_000)).toBe(61_000);
    expect(recommendationRetryAt('01', 1_000)).toBe(2_000);
    expect(recommendationRetryAt('060', 1_000)).toBe(61_000);
    expect(recommendationRetryAt('Thu, 01 Jan 1970 00:01:00 GMT', 1_000)).toBe(60_000);
    expect(recommendationRetryAt('Thu, 01 Jan 1970 00:00:00 GMT', 1_000)).toBe(1_000);
    for (const value of [null, '', '-2', '1.5', 'soon', '999999999999999999999', 'Fri, 01 Jan 1970 00:00:00 GMT']) {
      expect(recommendationRetryAt(value, 1_000)).toBeNull();
    }
  });

  it.each([200, 503])('bounds actual streamed bytes for HTTP %s, including lying Content-Length', async status => {
    const cap = status === 200 ? 256 * 1_024 : 8_192;
    const cancel = vi.fn();
    const stream = new ReadableStream<Uint8Array>({ start(controller) { controller.enqueue(new Uint8Array(cap)); controller.enqueue(new Uint8Array(1)); }, cancel });
    const transport = vi.fn<typeof fetch>(async () => new Response(stream, { status, headers: { 'Content-Type': 'application/json', 'Content-Length': '1' } }));
    expect(await subject(transport).request(token, recommendationInput, new AbortController().signal)).toEqual({ kind: 'transport', reason: 'contract' });
    expect(cancel).toHaveBeenCalledOnce();
  });

  it('bounds arrayBuffer fallback and rejects invalid UTF-8', async () => {
    const fallback = { body: null, status: 200, redirected: false, url: '', headers: new Headers({ 'Content-Type': 'application/json' }), arrayBuffer: async () => new Uint8Array(256 * 1_024 + 1).buffer } as Response;
    expect(await subject(vi.fn(async () => fallback)).request(token, recommendationInput, new AbortController().signal)).toEqual({ kind: 'transport', reason: 'contract' });
    const invalid = new Response(new Uint8Array([0xff]), { headers: { 'Content-Type': 'application/json' } });
    expect(await subject(vi.fn(async () => invalid)).request(token, recommendationInput, new AbortController().signal)).toEqual({ kind: 'transport', reason: 'contract' });
  });

  it.each(['fetch', 'decode'] as const)('enforces the whole 45s deadline during %s even if the transport ignores abort', async stage => {
    vi.useFakeTimers();
    let resolve!: (response: Response) => void;
    const responsePromise = new Promise<Response>(done => { resolve = done; });
    const cancel = vi.fn();
    const transport = vi.fn<typeof fetch>(() => stage === 'fetch' ? responsePromise : Promise.resolve(new Response(new ReadableStream({ cancel }), { headers: { 'Content-Type': 'application/json' } })));
    const pending = subject(transport).request(token, recommendationInput, new AbortController().signal);
    await vi.advanceTimersByTimeAsync(NATIVE_RECOMMENDATION_DEADLINE_MS - 1);
    expect(transport.mock.calls[0]![1]!.signal!.aborted).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    expect(await pending).toEqual({ kind: 'transport', reason: 'timeout' });
    expect(transport.mock.calls[0]![1]!.signal!.aborted).toBe(true);
    resolve(response(ready));
    if (stage === 'decode') expect(cancel).toHaveBeenCalledOnce();
    expect(transport).toHaveBeenCalledOnce();
  });

  it('settles abort promptly without waiting for a late fetch and never retries network failures', async () => {
    const controller = new AbortController();
    const transport = vi.fn<typeof fetch>(() => new Promise(() => {}));
    const pending = subject(transport).request(token, recommendationInput, controller.signal);
    controller.abort();
    expect(await pending).toEqual({ kind: 'transport', reason: 'aborted' });
    expect(transport).toHaveBeenCalledOnce();
    const network = vi.fn<typeof fetch>(async () => { throw new Error('offline'); });
    expect(await subject(network).request(token, recommendationInput, new AbortController().signal)).toEqual({ kind: 'transport', reason: 'network' });
    expect(network).toHaveBeenCalledOnce();
  });
});
