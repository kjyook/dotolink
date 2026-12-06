import { afterEach, describe, expect, it, vi } from 'vitest';
import { SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS } from '@pinpop/shared/saved-place-card-library-list-client';
import {
  SAVED_PLACE_LIBRARY_PROBLEM_TITLE,
  SAVED_PLACE_LIBRARY_PROBLEM_TYPE,
} from '@pinpop/shared/saved-place-library-ux';
vi.mock('../index', async () => import('./contract'));
import { requestCoursePlaceLibrary } from './library';
import {
  AUDIT,
  CARD_IDS,
  LIBRARY_ITEMS,
  tick,
  webCourseFixture,
} from '../../execution-queue/course-test-fixtures';
const ORIGIN = 'https://web.pinpop.test';
const value = {
  schemaVersion: 'pinpop-saved-place-library.v1',
  query: {
    category: 'ALL',
    favoriteOnly: false,
    execution: 'ALL',
    sort: 'RECENT',
    timeZone: 'Asia/Seoul',
    weekStart: '2026-09-28',
    weekEndExclusive: '2026-10-05',
  },
  library: { activeTotal: 2 },
  counts: { total: 2, pending: 2, thisWeek: 0, visited: 0 },
  items: [...LIBRARY_ITEMS].reverse().map((item) => ({ ...item, lastSavedAt: AUDIT })),
  page: { limit: 20, nextCursor: null },
};
function response(path: string, payload: unknown = value, status = 200, headers = {}) {
  const body = JSON.stringify(payload);
  const result = new Response(body, {
    status,
    headers: {
      'Content-Type': status === 200 ? 'application/json' : 'application/problem+json',
      'Content-Length': String(new TextEncoder().encode(body).length),
      'Cache-Control': 'private, no-store, max-age=0',
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
      ...headers,
    },
  });
  Object.defineProperty(result, 'url', { value: ORIGIN + path });
  return result;
}
function setup(implementation: typeof fetch) {
  vi.stubGlobal('window', { location: { origin: ORIGIN } });
  const fetch = vi.fn(implementation);
  vi.stubGlobal('fetch', fetch);
  return fetch;
}
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('course picker v2 failure classification and actual bounded GET retry', () => {
  it.each(['network', 'timeout', '503'] as const)(
    'retries actual %s once after 1s, retaining query and raw selection/name',
    async (failure) => {
      vi.useFakeTimers();
      const f = webCourseFixture();
      await tick();
      f.controller.createCourse();
      await tick();
      f.controller.togglePlace(CARD_IDS[0]);
      f.controller.showOrder();
      f.controller.setCourseName('  보존할 이름  ');
      const draft = f.controller.getSnapshot().courseDraft;
      f.controller.setSearch('장소');
      let attempt = 0;
      const fetch = setup(async (input) => {
        const path = String(input);
        attempt++;
        if (attempt === 1) {
          if (failure === 'network') throw new TypeError('network lost');
          if (failure === 'timeout') return new Promise<Response>(() => undefined);
          return response(
            path,
            {
              type: SAVED_PLACE_LIBRARY_PROBLEM_TYPE,
              title: SAVED_PLACE_LIBRARY_PROBLEM_TITLE,
              status: 503,
              code: 'SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE',
              retryable: true,
            },
            503,
          );
        }
        return response(path);
      });
      f.library.mockImplementation(requestCoursePlaceLibrary);
      const loading = f.controller.loadLibrary();
      await tick();
      if (failure === 'timeout')
        await vi.advanceTimersByTimeAsync(SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS);
      expect(fetch).toHaveBeenCalledTimes(1);
      await vi.advanceTimersByTimeAsync(999);
      expect(fetch).toHaveBeenCalledTimes(1);
      await vi.advanceTimersByTimeAsync(1);
      await loading;
      expect(fetch).toHaveBeenCalledTimes(2);
      expect(fetch.mock.calls[1]![0]).toBe(fetch.mock.calls[0]![0]);
      expect(f.controller.getSnapshot()).toMatchObject({
        reads: { library: 'ready' },
        courseDraft: draft,
      });
      expect(fetch.mock.calls[0]![1]).toMatchObject({
        method: 'GET',
        credentials: 'same-origin',
        mode: 'same-origin',
        redirect: 'error',
      });
      expect(f.mutate).not.toHaveBeenCalled();
      f.controller.dispose();
    },
  );
  it.each(['network', 'timeout'] as const)(
    'stops after a second actual %s failure',
    async (failure) => {
      vi.useFakeTimers();
      const f = webCourseFixture();
      await tick();
      f.controller.createCourse();
      await tick();
      const fetch = setup(async () => {
        if (failure === 'network') throw new TypeError('network');
        return new Promise<Response>(() => undefined);
      });
      f.library.mockImplementation(requestCoursePlaceLibrary);
      const loading = f.controller.loadLibrary();
      await tick();
      if (failure === 'timeout')
        await vi.advanceTimersByTimeAsync(SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS);
      await vi.advanceTimersByTimeAsync(1000);
      if (failure === 'timeout')
        await vi.advanceTimersByTimeAsync(SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS);
      await loading;
      await vi.advanceTimersByTimeAsync(1000);
      expect(fetch).toHaveBeenCalledTimes(2);
      expect(f.controller.getSnapshot().reads.library).toBe('error');
      f.controller.dispose();
    },
  );
  it.each(['body', 'headers', 'query'] as const)(
    'never retries an actual %s contract failure',
    async (failure) => {
      vi.useFakeTimers();
      const f = webCourseFixture();
      await tick();
      f.controller.createCourse();
      await tick();
      const fetch = setup(async (input) =>
        response(
          String(input),
          failure === 'body'
            ? {}
            : failure === 'query'
              ? { ...value, page: { limit: 19, nextCursor: null } }
              : value,
          200,
          failure === 'headers' ? { 'Content-Length': '1' } : {},
        ),
      );
      f.library.mockImplementation(requestCoursePlaceLibrary);
      await f.controller.loadLibrary();
      await vi.advanceTimersByTimeAsync(1000);
      expect(fetch).toHaveBeenCalledTimes(1);
      expect(f.controller.getSnapshot().reads.library).toBe('error');
      f.controller.dispose();
    },
  );
  it('does not retry or apply after owner changes during the retry delay', async () => {
    vi.useFakeTimers();
    const f = webCourseFixture();
    await tick();
    f.controller.createCourse();
    await tick();
    const fetch = setup(async () => {
      throw new TypeError('network');
    });
    f.library.mockImplementation(requestCoursePlaceLibrary);
    const loading = f.controller.loadLibrary();
    await tick();
    f.store.owner = 2;
    f.controller.setContext(2, true, true);
    await vi.advanceTimersByTimeAsync(1000);
    await loading;
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(f.controller.getSnapshot().courseDraft).toBeNull();
    f.controller.dispose();
  });
  it('retains legal v2 charset and classifies a stream failure as network', async () => {
    const fetch = setup(async (input) =>
      response(String(input), value, 200, { 'Content-Type': 'application/json; charset=utf-8' }),
    );
    expect(
      (await requestCoursePlaceLibrary({ limit: 20 }, new AbortController().signal)).kind,
    ).toBe('success');
    fetch.mockImplementation(async (input) => {
      const result = new Response(
        new ReadableStream({
          start(controller) {
            controller.error(new TypeError('body disconnected'));
          },
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      );
      Object.defineProperty(result, 'url', { value: ORIGIN + String(input) });
      return result;
    });
    expect(await requestCoursePlaceLibrary({ limit: 20 }, new AbortController().signal)).toEqual({
      kind: 'transport',
      reason: 'network',
      outcomeUnknown: false,
    });
  });
});
