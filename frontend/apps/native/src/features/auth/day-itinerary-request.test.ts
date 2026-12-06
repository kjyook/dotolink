import {afterEach, expect, it, vi} from 'vitest';
import {AuthenticatedNativeRecommendationRequester} from './recommendation-request/request';
import {AuthenticatedNativeCourseScheduleRequester, prepareNativeDayMutation} from './course-schedule-request/request';
import {dayResponse, dayDetail, DAY_EPOCH, DAY_NOW} from '../execution-queue/day-itinerary-test-fixtures';
const token = 'pp_at_v1.' + 'A'.repeat(43), origin = 'https://api.pinpop.test';
const json = (value: unknown, status = 200) => {const body = JSON.stringify(value); return new Response(body, {status, headers: {'Content-Type': 'application/json', 'Cache-Control': 'private, no-store, max-age=0', Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff', 'Content-Length': String(new TextEncoder().encode(body).length)}});};
afterEach(() => vi.useRealTimers());
it('uses the v2 Shared wire without a forced category and keeps the legacy requester callable explicitly', async () => {
  const transport = vi.fn<typeof fetch>(async () => json(dayResponse()));
  const requester = new AuthenticatedNativeRecommendationRequester({apiOrigin: origin, fetch: transport as typeof fetch});
  expect(await requester.requestDay(token, {query: '하루', scope: 'ALL_PLACES'}, new AbortController().signal, DAY_EPOCH)).toMatchObject({kind: 'success'});
  expect(transport.mock.calls[0]![0]).toBe(origin + '/api/v2/recommendations');
  expect(JSON.parse(String(transport.mock.calls[0]![1]!.body))).toEqual({query: '하루', scope: 'ALL_PLACES', allowExternal: false, intent: 'AUTO'});
  expect(new Headers(transport.mock.calls[0]![1]!.headers).get('Authorization')).toBe('Bearer ' + token);
});
it.each(['fetch', 'body'])('the 80s deadline includes %s without retry or fallback POST', async stage => {
  vi.useFakeTimers();
  const transport = vi.fn<typeof fetch>(() => stage === 'fetch' ? new Promise(() => {}) : Promise.resolve(new Response(new ReadableStream(), {headers: {'Content-Type': 'application/json'}})));
  const request = new AuthenticatedNativeRecommendationRequester({apiOrigin: origin, fetch: transport as typeof fetch}).requestDay(token, {query: '', scope: 'MY_PLACES'}, new AbortController().signal);
  await vi.advanceTimersByTimeAsync(79_999); expect(transport.mock.calls[0]![1]!.signal!.aborted).toBe(false);
  await vi.advanceTimersByTimeAsync(1); expect(await request).toEqual({kind: 'transport', reason: 'timeout'}); expect(transport).toHaveBeenCalledOnce();
});
it.each([404, 503])('exposes unsupported/off %s without sending the legacy recommendation', async status => {
  const transport = vi.fn<typeof fetch>(async () => json({code: 'RECOMMENDATION_UNAVAILABLE', retryable: true}, status));
  expect(await new AuthenticatedNativeRecommendationRequester({apiOrigin: origin, fetch: transport as typeof fetch}).requestDay(token, {query: '', scope: 'MY_PLACES'}, new AbortController().signal)).toMatchObject({kind: 'unavailable'});
  expect(transport).toHaveBeenCalledOnce();
});
it('reads the opt-in timetable and sends atomic create/update with immutable exact key/body and revision', async () => {
  const detail = dayDetail(), transport = vi.fn<typeof fetch>(async (_url, init) => init?.method === 'GET' ? json(detail) : json({schemaVersion: 'pinpop-day-itinerary-mutation.v1', dataEpoch: DAY_EPOCH,
    action: init?.method === 'POST' ? 'CREATE_DAY_ITINERARY' : 'UPDATE_DAY_ITINERARY', result: {courseId: detail.schedule.course.courseId, scheduleId: detail.schedule.scheduleId, revision: init?.method === 'POST' ? 1 : 2}}, init?.method === 'POST' ? 201 : 200));
  const requester = new AuthenticatedNativeCourseScheduleRequester({apiOrigin: origin, fetch: transport as typeof fetch, placeProfile: 'NAVER_V1'});
  expect(await requester.dayDetail(token, detail.schedule.scheduleId, new AbortController().signal, DAY_EPOCH)).toMatchObject({kind: 'success', value: detail});
  expect(transport.mock.calls[0]![0]).toBe(origin + '/api/v1/saved-place-schedules/' + detail.schedule.scheduleId + '?projection=day-itinerary-v1');
  for (const update of [false, true]) {
    const snapshot = prepareNativeDayMutation({name: '내 하루', plannedForDate: '2026-11-14', stops: detail.timetable!.stops},
      {key: '20000000-0000-4000-8000-000000000001', expectedRevision: update ? 1 : null}, DAY_EPOCH, update ? detail.schedule.scheduleId : undefined);
    expect((await requester.dayMutate(token, snapshot, new AbortController().signal)).kind).toBe('success');
    expect(transport.mock.calls.at(-1)![1]!.body).toBe(snapshot.request.body); expect(Object.isFrozen(snapshot.request.headers)).toBe(true);
    expect(new Headers(transport.mock.calls.at(-1)![1]!.headers).get('X-PinPop-Expected-Revision')).toBe(update ? '1' : null);
  }
});
it('classifies a lost mutation reply as unknown and does not resend automatically', async () => {
  const transport = vi.fn<typeof fetch>(async () => {throw Error('lost response');}), detail = dayDetail();
  const snapshot = prepareNativeDayMutation({name: '내 하루', plannedForDate: '2026-11-14', stops: detail.timetable!.stops}, {key: '20000000-0000-4000-8000-000000000001', expectedRevision: null}, DAY_EPOCH);
  expect(await new AuthenticatedNativeCourseScheduleRequester({apiOrigin: origin, fetch: transport as typeof fetch}).dayMutate(token, snapshot, new AbortController().signal)).toMatchObject({kind: 'transport', outcomeUnknown: true});
  expect(transport).toHaveBeenCalledOnce();
});
