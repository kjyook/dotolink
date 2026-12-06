import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  SAVED_PLACE_COURSE_MUTATION_STATUS,
  SAVED_PLACE_COURSE_PROBLEM_TYPE,
  SAVED_PLACE_COURSE_PROBLEM_TITLE,
} from '@pinpop/shared/saved-place-course';
import { prepareWebCourseMutation } from './contract';
import {
  AuthenticatedWebCourseScheduleRequester,
  type WebCourseRequesterDependencies,
} from './request';
import {
  COURSE_TEST_ID,
  COURSE_TEST_CARD,
  COURSE_TEST_KEY,
  courseTestDetail,
  courseTestMutations,
  courseTestReads,
  courseTestResponse,
} from './request-fixtures';

const CSRF = 'cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA';
const origin = 'https://web.pinpop.test';
const signal = () => new AbortController().signal;
const requester = (
  fetch: typeof globalThis.fetch,
  overrides: Partial<WebCourseRequesterDependencies> = {},
) =>
  new AuthenticatedWebCourseScheduleRequester({
    fetch: async (path, init) => {
      const response = await fetch(path, init);
      if (response.url === '')
        Object.defineProperty(response, 'url', { value: origin + String(path) });
      return response;
    },
    cookieHeader: () => '__Host-pinpop_csrf=' + CSRF,
    origin: () => origin,
    currentOwner: () => 1,
    recoverSession: async () => false,
    rebindCsrf: async () => undefined,
    ...overrides,
  });
const query = { kind: 'course', courseId: COURSE_TEST_ID } as const;
afterEach(() => vi.useRealTimers());

describe('Web course authenticated HTTP boundary', () => {
  it.each(courseTestReads)(
    'admits $request.kind only with exact private response and query echoes',
    async ({ request, path, value }) => {
      const fetch = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse(value));
      expect(await requester(fetch).read(request, signal())).toEqual({ kind: 'success', value });
      expect(fetch).toHaveBeenCalledOnce();
      expect(new Headers(fetch.mock.calls[0]![1]?.headers).has('Authorization')).toBe(false);
      expect(new Headers(fetch.mock.calls[0]![1]?.headers).has('X-PinPop-CSRF')).toBe(false);
      expect(fetch.mock.calls[0]![0]).toBe(path);
      expect(fetch.mock.calls[0]![1]).toMatchObject({
        method: 'GET',
        credentials: 'same-origin',
        mode: 'same-origin',
        redirect: 'error',
        cache: 'no-store',
        headers: { Accept: 'application/json, application/problem+json' },
      });
    },
  );
  it.each(courseTestMutations)(
    'sends $input.action with a frozen canonical snapshot and exact receipt',
    async ({ snapshot, receipt }) => {
      const fetch = vi.fn<typeof globalThis.fetch>(async () =>
        courseTestResponse(receipt, SAVED_PLACE_COURSE_MUTATION_STATUS[snapshot.action]),
      );
      const onDispatched = vi.fn();
      expect(await requester(fetch).mutate(snapshot, signal(), onDispatched)).toEqual({
        kind: 'success',
        value: receipt,
      });
      expect(onDispatched).toHaveBeenCalledOnce();
      const [url, init] = fetch.mock.calls[0]!;
      expect(url).toBe(snapshot.path);
      expect(init).toMatchObject({
        method: snapshot.method,
        credentials: 'same-origin',
        mode: 'same-origin',
        redirect: 'error',
        cache: 'no-store',
      });
      expect(init!.body).toBe(snapshot.body);
      const headers = new Headers(init!.headers);
      expect(headers.get('Idempotency-Key')).toBe(COURSE_TEST_KEY);
      expect(headers.get('X-PinPop-CSRF')).toBe(CSRF);
      expect(headers.has('Authorization')).toBe(false);
      for (const [key, value] of Object.entries(snapshot.headers))
        expect(headers.get(key)).toBe(value);
      expect(Object.isFrozen(snapshot)).toBe(true);
      expect(Object.isFrozen(snapshot.headers)).toBe(true);
      if (snapshot.action.endsWith('SCHEDULE') && snapshot.body !== undefined)
        expect(JSON.parse(snapshot.body).startTime).toBeNull();
      if (snapshot.action.endsWith('COURSE') && snapshot.body !== undefined)
        expect(JSON.parse(snapshot.body).name).toBe('직접 코스');
      if (snapshot.method === 'DELETE') expect(headers.get('Content-Type')).toBeNull();
    },
  );

  it.each(['stream', 'arrayBuffer'] as const)(
    'classifies %s body I/O failure as network and never resends a write',
    async (channel) => {
      const broken = (value: unknown, status: number) => {
        const response = courseTestResponse(value, status);
        if (channel === 'stream')
          Object.defineProperty(response, 'body', {
            value: new ReadableStream<Uint8Array>({
              start(controller) {
                controller.error(new Error('Disconnected'));
              },
            }),
          });
        else {
          Object.defineProperty(response, 'body', { value: null });
          response.arrayBuffer = vi.fn(async () => {
            throw new Error('Disconnected');
          });
        }
        return response;
      };
      const get = vi.fn<typeof globalThis.fetch>(async () => broken(courseTestDetail, 200));
      expect(await requester(get).read(query, signal())).toEqual({
        kind: 'transport',
        reason: 'network',
        outcomeUnknown: false,
      });
      expect(get).toHaveBeenCalledOnce();
      const row = courseTestMutations[0]!;
      const write = vi.fn<typeof globalThis.fetch>(async () =>
        broken(row.receipt, SAVED_PLACE_COURSE_MUTATION_STATUS[row.snapshot.action]),
      );
      expect(await requester(write).mutate(row.snapshot, signal())).toEqual({
        kind: 'transport',
        reason: 'network',
        outcomeUnknown: true,
      });
      expect(write).toHaveBeenCalledOnce();
    },
  );

  const invalidHeaders: readonly Readonly<Record<string, string>>[] = [
    { 'Content-Type': 'application/json;charset=UTF-8' },
    { 'Content-Type': 'text/html' },
    { 'Content-Length': '01' },
    { 'Content-Length': '0' },
    { 'Cache-Control': 'no-store' },
    { Pragma: 'cache' },
    { 'X-Content-Type-Options': 'none' },
    { ETag: '"unexpected"' },
  ];
  it.each(invalidHeaders)('rejects success with non-contract headers %j', async (headers) => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () =>
      courseTestResponse(courseTestDetail, 200, headers),
    );
    expect(await requester(fetch).read(query, signal())).toMatchObject({
      kind: 'transport',
      reason: 'contract',
      outcomeUnknown: false,
    });
    expect(fetch).toHaveBeenCalledOnce();
  });
  it.each([
    { ...courseTestDetail, revision: '2' },
    { ...courseTestDetail, extra: true },
    { ...courseTestDetail, courseId: COURSE_TEST_CARD },
    { ...courseTestDetail, stops: [] },
  ])('rejects malformed or mismatched identity payload without retry', async (value) => {
    const fetch = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse(value));
    expect(await requester(fetch).read(query, signal())).toMatchObject({
      kind: 'transport',
      reason: 'contract',
    });
    expect(fetch).toHaveBeenCalledOnce();
  });
  it.each([1, 2, 4])('checks receipt target/revision/count for write index %s', async (index) => {
    const row = courseTestMutations[index]!;
    const receipt = {
      ...row.receipt,
      result: {
        ...row.receipt.result,
        ...(index === 2 ? { deletedScheduleCount: 0 } : { revision: 2 }),
      },
    };
    const fetch = vi.fn<typeof globalThis.fetch>(async () =>
      courseTestResponse(receipt, SAVED_PLACE_COURSE_MUTATION_STATUS[row.snapshot.action]),
    );
    expect(await requester(fetch).mutate(row.snapshot, signal())).toMatchObject({
      kind: 'transport',
      reason: 'contract',
      outcomeUnknown: true,
    });
  });

  it('strictly rejects duplicate JSON members and excessive calendar bytes', async () => {
    const body = '{"schemaVersion":"x","schemaVersion":"x"}';
    const duplicate = new Response(body, {
      status: 200,
      headers: {
        'Content-Type': 'application/json',
        'Content-Length': String(body.length),
        'Cache-Control': 'private, no-store, max-age=0',
        Pragma: 'no-cache',
        'X-Content-Type-Options': 'nosniff',
      },
    });
    expect(await requester(vi.fn(async () => duplicate)).read(query, signal())).toMatchObject({
      kind: 'transport',
      reason: 'contract',
    });
    const fetch = vi.fn<typeof globalThis.fetch>(async () => courseTestResponse('x'.repeat(4096)));
    expect(
      await requester(fetch).read({ kind: 'calendar', weekStart: '2026-09-28' }, signal()),
    ).toMatchObject({ kind: 'transport', reason: 'contract' });
  });
  it('applies the 10 second deadline to body decoding, ignores a late body, and performs no mutation resend', async () => {
    vi.useFakeTimers();
    const row = courseTestMutations[0]!;
    let finish!: (bytes: ArrayBuffer) => void;
    const valid = courseTestResponse(row.receipt, 201);
    const response = {
      status: 201,
      redirected: false,
      url: '',
      headers: valid.headers,
      body: null,
      arrayBuffer: () =>
        new Promise<ArrayBuffer>((resolve) => {
          finish = resolve;
        }),
    } as Response;
    const fetch = vi.fn<typeof globalThis.fetch>(async () => response);
    const work = requester(fetch).mutate(row.snapshot, signal());
    await Promise.resolve();
    await vi.advanceTimersByTimeAsync(9999);
    let completed = false;
    void work.then(() => {
      completed = true;
    });
    await Promise.resolve();
    expect(completed).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    expect(await work).toEqual({ kind: 'transport', reason: 'timeout', outcomeUnknown: true });
    finish(await valid.arrayBuffer());
    await vi.advanceTimersByTimeAsync(20_000);
    expect(fetch).toHaveBeenCalledOnce();
  });
  it('settles caller abort even when fetch ignores the abort signal and discards late success', async () => {
    const row = courseTestMutations[2]!;
    let finish!: (value: Response) => void;
    const fetch = vi.fn<typeof globalThis.fetch>(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    );
    const caller = new AbortController();
    const work = requester(fetch).mutate(row.snapshot, caller.signal);
    caller.abort();
    expect(await work).toEqual({ kind: 'transport', reason: 'aborted', outcomeUnknown: true });
    finish(courseTestResponse(row.receipt));
    await Promise.resolve();
    expect(fetch).toHaveBeenCalledOnce();
  });
  it('does not mark a mutation dispatched when preflight rejects its owner or caller signal', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>(),
      onDispatched = vi.fn();
    const client = requester(fetch),
      snapshot = courseTestMutations[0]!.snapshot;
    await requester(fetch, { currentOwner: () => null }).mutate(snapshot, signal(), onDispatched);
    const caller = new AbortController();
    caller.abort();
    await client.mutate(snapshot, caller.signal, onDispatched);
    expect(fetch).not.toHaveBeenCalled();
    expect(onDispatched).not.toHaveBeenCalled();
  });
  it('dispatches neither a closed owner, invalid queries nor already aborted requests', async () => {
    const fetch = vi.fn<typeof globalThis.fetch>();
    const client = requester(fetch);
    expect(
      await requester(fetch, { currentOwner: () => null }).read(query, signal()),
    ).toMatchObject({ kind: 'transport', outcomeUnknown: false });
    expect(
      await client.read({ kind: 'calendar', weekStart: '2026-10-04' }, signal()),
    ).toMatchObject({ kind: 'transport', outcomeUnknown: false });
    const caller = new AbortController();
    caller.abort();
    expect(await client.mutate(courseTestMutations[0]!.snapshot, caller.signal)).toMatchObject({
      kind: 'transport',
      outcomeUnknown: false,
    });
    expect(fetch).not.toHaveBeenCalled();
    expect(() =>
      prepareWebCourseMutation(
        { action: 'CREATE_COURSE', body: { name: ' ', cardIds: [COURSE_TEST_CARD] } },
        COURSE_TEST_KEY,
      ),
    ).toThrow();
  });
  it.each([500, 503])(
    'returns exact feature problem %s once without automatically retrying writes',
    async (status) => {
      vi.useFakeTimers();
      const problem = {
        type: SAVED_PLACE_COURSE_PROBLEM_TYPE,
        title: SAVED_PLACE_COURSE_PROBLEM_TITLE,
        status,
        code: status === 503 ? 'COURSE_TEMPORARILY_UNAVAILABLE' : 'COURSE_INTERNAL_ERROR',
        retryable: status === 503,
      };
      const fetch = vi.fn<typeof globalThis.fetch>(async () =>
        courseTestResponse(problem, status, { 'Content-Type': 'application/problem+json' }),
      );
      const row = courseTestMutations[2]!;
      expect(await requester(fetch).mutate(row.snapshot, signal())).toEqual({
        kind: 'problem',
        problem,
      });
      await vi.advanceTimersByTimeAsync(20_000);
      expect(fetch).toHaveBeenCalledOnce();
    },
  );
});
