import { afterEach, describe, expect, it, vi } from 'vitest';
import { SAVED_PLACE_COURSE_MUTATION_STATUS, SAVED_PLACE_COURSE_PROBLEM_TYPE, SAVED_PLACE_COURSE_PROBLEM_TITLE } from '@pinpop/shared/saved-place-course';
import { prepareNativeCourseMutation } from './contract';
import { AuthenticatedNativeCourseScheduleRequester } from './request';
import { COURSE_TEST_ID, COURSE_TEST_CARD, COURSE_TEST_KEY, courseTestDetail, courseTestMutations, courseTestReads, courseTestResponse } from './request-fixtures';

const TOKEN = 'pp_at_v1.cGlucG9wLWZpeHR1cmUtYWNjZXNzAAAAAAAAAAAAAAA';
const origin = 'https://api.pinpop.test';
const signal = () => new AbortController().signal;
const requester = (fetch: (...args: Parameters<typeof globalThis.fetch>) => ReturnType<typeof globalThis.fetch>) => new AuthenticatedNativeCourseScheduleRequester({ apiOrigin: origin, fetch: fetch as typeof globalThis.fetch });
const query = { kind: 'course', courseId: COURSE_TEST_ID } as const;
afterEach(() => vi.useRealTimers());

describe('Native course authenticated HTTP boundary', () => {
  it.each(courseTestReads)('admits $request.kind only with exact private response and query echoes', async ({ request, path, value }) => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse(value));
    expect(await requester(fetch).read(TOKEN, request, signal())).toEqual({ kind: 'success', value });
    expect(fetch).toHaveBeenCalledOnce();
    expect(fetch.mock.calls[0]![0]).toBe(origin + path);
    expect(fetch.mock.calls[0]![1]).toMatchObject({ method: 'GET', credentials: 'omit', redirect: 'error', cache: 'no-store', headers: { Authorization: 'Bearer ' + TOKEN } });
  });
  it.each(courseTestMutations)('sends $input.action with a frozen canonical snapshot and exact receipt', async ({ snapshot, receipt }) => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse(receipt, SAVED_PLACE_COURSE_MUTATION_STATUS[snapshot.action]));
    const onDispatched = vi.fn();
    expect(await requester(fetch).mutate(TOKEN, snapshot, signal(), onDispatched)).toEqual({ kind: 'success', value: receipt });
    expect(onDispatched).toHaveBeenCalledOnce();
    const [url, init] = fetch.mock.calls[0]!;
    expect(url).toBe(origin + snapshot.path);
    expect(init).toMatchObject({ method: snapshot.method, credentials: 'omit', redirect: 'error', cache: 'no-store' });
    expect(init!.body).toBe(snapshot.body);
    const headers = new Headers(init!.headers);
    expect(headers.get('Idempotency-Key')).toBe(COURSE_TEST_KEY);
    for (const [key, value] of Object.entries(snapshot.headers)) expect(headers.get(key)).toBe(value);
    expect(Object.isFrozen(snapshot)).toBe(true);
    expect(Object.isFrozen(snapshot.headers)).toBe(true);
    if (snapshot.action.endsWith('SCHEDULE') && snapshot.body !== undefined) expect(JSON.parse(snapshot.body).startTime).toBeNull();
    if (snapshot.action.endsWith('COURSE') && snapshot.body !== undefined) expect(JSON.parse(snapshot.body).name).toBe('직접 코스');
    if (snapshot.method === 'DELETE') expect(headers.get('Content-Type')).toBeNull();
  });

  it.each(['stream', 'arrayBuffer'] as const)('classifies %s body I/O failure as network and never resends a write', async (channel) => {
    const broken = (value: unknown, status: number) => {
      const response = courseTestResponse(value, status);
      if (channel === 'stream') Object.defineProperty(response, 'body', { value: new ReadableStream<Uint8Array>({ start(controller) { controller.error(new Error('Disconnected')); } }) });
      else {
        Object.defineProperty(response, 'body', { value: null });
        response.arrayBuffer = vi.fn(async () => { throw new Error('Disconnected'); });
      }
      return response;
    };
    const get = vi.fn<typeof globalThis.fetch>(async () => broken(courseTestDetail, 200));
    expect(await requester(get).read(TOKEN, query, signal())).toEqual({ kind: 'transport', reason: 'network', outcomeUnknown: false });
    expect(get).toHaveBeenCalledOnce();
    const row = courseTestMutations[0]!;
    const write = vi.fn<typeof globalThis.fetch>(async () => broken(row.receipt, SAVED_PLACE_COURSE_MUTATION_STATUS[row.snapshot.action]));
    expect(await requester(write).mutate(TOKEN, row.snapshot, signal())).toEqual({ kind: 'transport', reason: 'network', outcomeUnknown: true });
    expect(write).toHaveBeenCalledOnce();
  });

  const invalidHeaders: readonly Readonly<Record<string, string>>[] = [
    { 'Content-Type': 'application/json;charset=UTF-8' }, { 'Content-Type': 'text/html' },
    { 'Content-Length': '01' }, { 'Content-Length': '0' }, { 'Cache-Control': 'no-store' },
    { Pragma: 'cache' }, { 'X-Content-Type-Options': 'none' }, { ETag: '"unexpected"' },
  ];
  it.each(invalidHeaders)('rejects success with non-contract headers %j', async (headers) => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse(courseTestDetail, 200, headers));
    expect(await requester(fetch).read(TOKEN, query, signal())).toMatchObject({ kind: 'transport', reason: 'contract', outcomeUnknown: false });
    expect(fetch).toHaveBeenCalledOnce();
  });
  it.each([
    { ...courseTestDetail, revision: '2' }, { ...courseTestDetail, extra: true },
    { ...courseTestDetail, courseId: COURSE_TEST_CARD }, { ...courseTestDetail, stops: [] },
  ])('rejects malformed or mismatched identity payload without retry', async (value) => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse(value));
    expect(await requester(fetch).read(TOKEN, query, signal())).toMatchObject({ kind: 'transport', reason: 'contract' });
    expect(fetch).toHaveBeenCalledOnce();
  });
  it.each([1,2,4])('checks receipt target/revision/count for write index %s', async (index) => {
    const row = courseTestMutations[index]!;
    const receipt = { ...row.receipt, result: { ...row.receipt.result, ...(index === 2 ? { deletedScheduleCount: 0 } : { revision: 2 }) } };
    const fetch = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse(receipt, SAVED_PLACE_COURSE_MUTATION_STATUS[row.snapshot.action]));
    expect(await requester(fetch).mutate(TOKEN, row.snapshot, signal())).toMatchObject({ kind: 'transport', reason: 'contract', outcomeUnknown: true });
  });

  it('strictly rejects duplicate JSON members and excessive calendar bytes', async () => {
    const body = '{"schemaVersion":"x","schemaVersion":"x"}';
    const duplicate = new Response(body, { status: 200, headers: { 'Content-Type': 'application/json', 'Content-Length': String(body.length), 'Cache-Control': 'private, no-store, max-age=0', Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff' } });
    expect(await requester(vi.fn(async () => duplicate)).read(TOKEN, query, signal())).toMatchObject({ kind: 'transport', reason: 'contract' });
    const fetch = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse('x'.repeat(4096)));
    expect(await requester(fetch).read(TOKEN, { kind: 'calendar', weekStart: '2026-09-28' }, signal())).toMatchObject({ kind: 'transport', reason: 'contract' });
  });
  it('applies the 10 second deadline to body decoding, ignores a late body, and performs no mutation resend', async () => {
    vi.useFakeTimers();
    const row = courseTestMutations[0]!;
    let finish!: (bytes: ArrayBuffer) => void;
    const valid = courseTestResponse(row.receipt, 201);
    const response = { status: 201, redirected: false, url: '', headers: valid.headers, body: null,
      arrayBuffer: () => new Promise<ArrayBuffer>((resolve) => { finish = resolve; }) } as Response;
    const fetch = vi.fn<typeof globalThis.fetch>(async () => response);
    const work = requester(fetch).mutate(TOKEN, row.snapshot, signal());
    await Promise.resolve(); await vi.advanceTimersByTimeAsync(9999);
    let completed = false; void work.then(() => { completed = true; }); await Promise.resolve(); expect(completed).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    expect(await work).toEqual({ kind: 'transport', reason: 'timeout', outcomeUnknown: true });
    finish(await valid.arrayBuffer()); await vi.advanceTimersByTimeAsync(20_000);
    expect(fetch).toHaveBeenCalledOnce();
  });
  it('settles caller abort even when fetch ignores the abort signal and discards late success', async () => {
    const row = courseTestMutations[2]!; let finish!: (value: Response) => void;
    const fetch = vi.fn<typeof globalThis.fetch>(() => new Promise((resolve) => { finish = resolve; }));
    const caller = new AbortController();
    const work = requester(fetch).mutate(TOKEN, row.snapshot, caller.signal); caller.abort();
    expect(await work).toEqual({ kind: 'transport', reason: 'aborted', outcomeUnknown: true });
    finish(courseTestResponse(row.receipt)); await Promise.resolve();
    expect(fetch).toHaveBeenCalledOnce();
  });
  it('does not mark a mutation dispatched when preflight rejects its token or caller signal', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>(), onDispatched = vi.fn();
    const client = requester(fetch), snapshot = courseTestMutations[0]!.snapshot;
    await client.mutate('invalid', snapshot, signal(), onDispatched);
    const caller = new AbortController(); caller.abort();
    await client.mutate(TOKEN, snapshot, caller.signal, onDispatched);
    expect(fetch).not.toHaveBeenCalled(); expect(onDispatched).not.toHaveBeenCalled();
  });
  it('dispatches neither invalid tokens, invalid queries nor already aborted requests', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>();
    const client = requester(fetch);
    expect(await client.read('not-a-token', query, signal())).toMatchObject({ kind: 'transport', outcomeUnknown: false });
    expect(await client.read(TOKEN, { kind: 'calendar', weekStart: '2026-10-04' }, signal())).toMatchObject({ kind: 'transport', outcomeUnknown: false });
    const caller = new AbortController(); caller.abort();
    expect(await client.mutate(TOKEN, courseTestMutations[0]!.snapshot, caller.signal)).toMatchObject({ kind: 'transport', outcomeUnknown: false });
    expect(fetch).not.toHaveBeenCalled();
    expect(() => prepareNativeCourseMutation({ action: 'CREATE_COURSE', body: { name: ' ', cardIds: [COURSE_TEST_CARD] } }, COURSE_TEST_KEY)).toThrow();
  });
  it.each([500,503])('returns exact feature problem %s once without automatically retrying writes', async (status) => {
    vi.useFakeTimers();
    const problem = { type: SAVED_PLACE_COURSE_PROBLEM_TYPE, title: SAVED_PLACE_COURSE_PROBLEM_TITLE, status,
      code: status === 503 ? 'COURSE_TEMPORARILY_UNAVAILABLE' : 'COURSE_INTERNAL_ERROR', retryable: status === 503 };
    const fetch = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse(problem, status, { 'Content-Type': 'application/problem+json' }));
    const row = courseTestMutations[2]!;
    expect(await requester(fetch).mutate(TOKEN, row.snapshot, signal())).toEqual({ kind: 'problem', problem });
    await vi.advanceTimersByTimeAsync(20_000); expect(fetch).toHaveBeenCalledOnce();
  });
});

it('keeps stop identity and reads TikTok provenance on a newer server from the same Native course request', async () => {
  const {default: wire} = await import('../../../../../../packages/shared/src/saved-place-course/fixtures/neutral-course-wire.json');
  const source = {platform: 'TIKTOK', url: 'https://www.tiktok.com/@pinpop/photo/1234'};
  const preview = {kind: 'SOURCE_PREVIEW', url: 'https://p16-common-sign.tiktokcdn.com/place.jpg'};
  const newDetail = {...wire.detail, schemaVersion: 'saved-place-course.tiktok.v1',
    stops: wire.detail.stops.map((stop, index) => ({...stop, place: stop.place === null ? null : {
      ...stop.place, primarySource: index === 0 ? source : null,
      thumbnail: index === 0 ? preview : stop.place.thumbnail,
    }}))};
  const fetch = vi.fn<typeof globalThis.fetch>()
    .mockResolvedValueOnce(courseTestResponse(wire.detail))
    .mockResolvedValueOnce(courseTestResponse(newDetail, 200, {'X-PinPop-Source-Contract': 'tiktok-v1'}));
  const client = new AuthenticatedNativeCourseScheduleRequester({apiOrigin: origin, fetch: fetch as typeof globalThis.fetch, placeProfile: 'NAVER_V1'});
  const request = {kind: 'course', courseId: wire.detail.courseId} as const;
  const legacy = await client.read(TOKEN, request, signal());
  const current = await client.read(TOKEN, request, signal());
  if (legacy.kind !== 'success' || current.kind !== 'success') throw new Error('Expected both course versions');
  expect(current.value.stops.map(stop => [stop.cardId, stop.ordinal, stop.availability]))
    .toEqual(legacy.value.stops.map(stop => [stop.cardId, stop.ordinal, stop.availability]));
  expect(current.value.stops[0]?.place).toMatchObject({primarySource: source, thumbnail: preview});
  expect(new Headers(fetch.mock.calls[1]?.[1]?.headers).get('X-PinPop-Source-Contract')).toBe('tiktok-v1');
});

it('asks NAVER_V1 list reads for the preview projection and picks the parser from the echo', async () => {
  const {default: wire} = await import('../../../../../../packages/shared/src/saved-place-course/fixtures/list-preview-wire.json');
  const echo = {'X-PinPop-Source-Contract': 'tiktok-v1', 'X-PinPop-Course-List-Projection': 'list-preview-v1'};
  const plainCourses = {...wire.courses, items: wire.courses.items.map(({previewStops: _ignored, ...row}) => row)};
  const fetch = vi.fn<typeof globalThis.fetch>()
    .mockResolvedValueOnce(courseTestResponse(wire.courses, 200, echo))
    .mockResolvedValueOnce(courseTestResponse(plainCourses, 200, {'X-PinPop-Source-Contract': 'tiktok-v1'}))
    .mockResolvedValueOnce(courseTestResponse(wire.schedules, 200, echo))
    .mockResolvedValueOnce(courseTestResponse(plainCourses, 200, {'X-PinPop-Course-List-Projection': 'list-preview-v1'}));
  const client = new AuthenticatedNativeCourseScheduleRequester({apiOrigin: origin, fetch: fetch as typeof globalThis.fetch, placeProfile: 'NAVER_V1'});
  const opted = await client.read(TOKEN, {kind: 'courses', limit: 20}, signal());
  if (opted.kind !== 'success') throw new Error('Expected projected courses');
  expect(opted.value.items[0]).toMatchObject({previewStops: [{ordinal: 1}, {ordinal: 2}, {ordinal: 3}]});
  expect(new Headers(fetch.mock.calls[0]?.[1]?.headers).get('X-PinPop-Course-List-Projection')).toBe('list-preview-v1');
  const fallback = await client.read(TOKEN, {kind: 'courses', limit: 20}, signal());
  if (fallback.kind !== 'success') throw new Error('Expected the existing course list');
  expect('previewStops' in fallback.value.items[0]!).toBe(false);
  const schedules = await client.read(TOKEN, {kind: 'schedules', plannedForDate: '2026-11-20', limit: 20}, signal());
  if (schedules.kind !== 'success') throw new Error('Expected projected schedules');
  expect(schedules.value.items.map(item => 'kind' in item ? item.kind : null)).toEqual(['DAY_ITINERARY', 'REUSABLE']);
  expect(await client.read(TOKEN, {kind: 'courses', limit: 20}, signal())).toMatchObject({kind: 'transport', reason: 'contract'});
});

it('never sends the projection outside NAVER_V1 list reads and rejects an unrequested echo', async () => {
  const fetch = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse(courseTestReads[0]!.value, 200, {'X-PinPop-Course-List-Projection': 'list-preview-v1'}));
  expect(await requester(fetch).read(TOKEN, courseTestReads[0]!.request, signal())).toMatchObject({kind: 'transport', reason: 'contract'});
  expect(new Headers(fetch.mock.calls[0]?.[1]?.headers).get('X-PinPop-Course-List-Projection')).toBeNull();
  const detail = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse(courseTestDetail));
  const client = new AuthenticatedNativeCourseScheduleRequester({apiOrigin: origin, fetch: detail as typeof globalThis.fetch, placeProfile: 'NAVER_V1'});
  await client.read(TOKEN, query, signal());
  expect(new Headers(detail.mock.calls[0]?.[1]?.headers).get('X-PinPop-Course-List-Projection')).toBeNull();
});
