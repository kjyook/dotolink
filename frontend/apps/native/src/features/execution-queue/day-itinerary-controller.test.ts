import { expect, it, vi } from 'vitest';
vi.mock('../auth', async () => ({...await import('../auth/course-schedule-request/request'), ...await import('../auth/course-schedule-request/contract'), ...await import('../auth/recommendation-request/contract'), ...await import('../auth/recommendation-preference-request/contract')}));
import { NativeDayController, savedPlaceCoordinate } from './day-itinerary-controller';
import { dayResponse, externalDayItem, ownedDayItem, dayCandidate, nativeDayFixture, DAY_CONTEXT, DAY_NOW } from './day-itinerary-test-fixtures';

it('saves an edited day with one atomic mutation, no recommendation replay, and the original prompt time is not enforced again', async () => {
  const f = nativeDayFixture(NativeDayController); await f.controller.recommend(); f.controller.start('12:00'); f.controller.duration(0, {stayMinutes: 90});
  f.controller.arrival(1, '15:00'); f.controller.edit({name: '수정한 하루'}); await f.controller.save();
  expect(f.mutate).toHaveBeenCalledOnce(); const snapshot = f.mutate.mock.calls[0]![0], body = JSON.parse(snapshot.request.body);
  expect(body).toMatchObject({name: '수정한 하루', stops: [{arrivalTime: '12:00', stayMinutes: 90}, {arrivalTime: '15:00'}]});
  expect(f.save).not.toHaveBeenCalled(); expect(f.recommend).toHaveBeenCalledOnce(); expect(f.saved).toHaveBeenCalledOnce();
});
it('retains direct times when reordered, reports overlap and allows a user-edited long travel estimate', async () => {
  const f = nativeDayFixture(NativeDayController); await f.controller.recommend(); f.controller.move(0, 1);
  expect(f.controller.getSnapshot().draft!.stops.map(s => s.arrivalTime)).toEqual(['11:00', '10:00']); expect(f.controller.canSave()).toBe(false);
  f.controller.start('10:00'); f.controller.duration(0, {travelMinutesToNext: 65}); expect(f.controller.canSave()).toBe(true);
  await f.controller.save(); expect(JSON.parse(f.mutate.mock.calls[0]![0].request.body).stops[0].travelMinutesToNext).toBe(65);
});
it('allows a failed-model PARTIAL without a timetable to be completed manually', async () => {
  const f = nativeDayFixture(NativeDayController); f.store.next = {...f.store.next, status: 'PARTIAL', timetable: null}; await f.controller.recommend();
  expect(f.controller.getSnapshot().draft!.stops).toHaveLength(2); expect(f.controller.canSave()).toBe(false);
  f.controller.start('09:00'); expect(f.controller.canSave()).toBe(true); await f.controller.save(); expect(f.saved).toHaveBeenCalledOnce();
});
it('tells the screen when only the visit times block the save, and never when something else does', async () => {
  const f = nativeDayFixture(NativeDayController); f.store.next = {...f.store.next, status: 'PARTIAL', timetable: null}; await f.controller.recommend();
  expect(f.controller.canSave()).toBe(false); expect(f.controller.needsTimes()).toBe(true);
  await f.controller.save(); expect(f.mutate).not.toHaveBeenCalled();
  f.controller.edit({name: ' '}); expect(f.controller.needsTimes()).toBe(false);
  f.controller.edit({name: '하루'}); f.controller.start('09:00'); expect(f.controller.canSave()).toBe(true); expect(f.controller.needsTimes()).toBe(false);
});
it('reuses completed cards and the exact pending card key/body before any expired-proof re-search', async () => {
  const f = nativeDayFixture(NativeDayController); f.store.next = dayResponse([externalDayItem(), externalDayItem(2)]); await f.controller.recommend();
  f.save.mockResolvedValueOnce({kind: 'success', value: {schemaVersion: 'map-save.v3', dataEpoch: DAY_CONTEXT.dataEpoch, cardId: ownedDayItem().cardId!, outcome: 'CREATED', revision: 1, placeId: dayCandidate().placeId, identityScheme: 'NAVER_LOCAL_PUBLIC_V1'}}).mockResolvedValueOnce({kind: 'transport'});
  await f.controller.save(); expect(f.controller.getSnapshot().phase).toBe('unknown'); expect(Object.keys(f.controller.getSnapshot().savedCards)).toHaveLength(1);
  const pending = f.controller.getSnapshot().pendingCard!; f.store.now = Date.parse(DAY_CONTEXT.expiresAt) + 1;
  f.controller.setContext(false); f.controller.setContext(true); await f.controller.save();
  expect(f.save).toHaveBeenCalledTimes(3); expect(f.save.mock.calls[2]!.slice(0, 2)).toEqual([pending.body, pending.key]);
  expect(f.proof).toHaveBeenCalledTimes(2); expect(f.search).not.toHaveBeenCalled(); expect(f.mutate).toHaveBeenCalledOnce();
});
it('recovers an unknown itinerary using the identical frozen request and never saves its cards twice', async () => {
  const f = nativeDayFixture(NativeDayController); await f.controller.recommend(); f.mutate.mockResolvedValueOnce({kind: 'transport', reason: 'network', outcomeUnknown: true});
  await f.controller.save(); const snapshot = f.controller.getSnapshot().pendingSave; f.controller.edit({name: '차단된 변경'});
  await f.controller.save(); expect(f.mutate.mock.calls[0]![0]).toBe(snapshot); expect(f.mutate.mock.calls[1]![0]).toBe(snapshot);
  expect(f.controller.getSnapshot().draft).toBeNull(); expect(f.recommend).toHaveBeenCalledOnce();
});
it('reconfirms a definitively expired uncommitted proof while keeping completed cards', async () => {
  const f = nativeDayFixture(NativeDayController); f.store.next = dayResponse([externalDayItem()]); await f.controller.recommend();
  f.proof.mockResolvedValueOnce({kind: 'problem', problem: {code: 'PROOF_EXPIRED', status: 409, retryable: false}});
  await f.controller.save(); expect(f.search).toHaveBeenCalledOnce(); expect(f.controller.getSnapshot().choice).not.toBeNull(); expect(f.save).not.toHaveBeenCalled();
  f.controller.choose(dayCandidate()); await f.controller.save(); expect(f.save).toHaveBeenCalledOnce(); expect(f.mutate).toHaveBeenCalledOnce();
});
it('automatically continues a single save after re-searching the same public identity, but waits for a changed identity', async () => {
  for (const same of [true, false]) {
    const f = nativeDayFixture(NativeDayController); f.store.next = dayResponse([{...externalDayItem(), source: 'PUBLIC_DB', naverCandidate: null, searchContextId: null, publicPlaceId: dayCandidate(same ? 1 : 2).placeId}]);
    await f.controller.recommend(); await f.controller.save(); expect(f.search).toHaveBeenCalledOnce();
    expect(f.mutate).toHaveBeenCalledTimes(same ? 1 : 0); expect(f.controller.getSnapshot().choice !== null).toBe(!same);
  }
});
it('does not dispatch a known duplicate card or a stale-owner result', async () => {
  const f = nativeDayFixture(NativeDayController); f.store.next = dayResponse([ownedDayItem(), {...ownedDayItem(), candidateId: 'other'}]); await f.controller.recommend();
  await f.controller.save(); expect(f.mutate).not.toHaveBeenCalled();
  let resolve!: (value: Awaited<ReturnType<typeof f.port.recommend>>) => void;
  f.recommend.mockImplementationOnce(() => new Promise(done => {resolve = done;})); const pending = f.controller.recommend();
  f.store.owner = 'new-owner:2'; f.controller.setContext(true); resolve({kind: 'success', value: dayResponse()}); await pending;
  expect(f.controller.getSnapshot().draft).toBeNull(); expect(f.controller.getSnapshot().input.query).toBe('');
});
it('keeps edits through a conflict and explicit latest-revision check, then copies to a new itinerary without the old target', async () => {
  const f = nativeDayFixture(NativeDayController); await f.controller.load(f.store.detail.schedule.scheduleId); f.controller.editDetail(); f.controller.edit({name: '작성 중'});
  f.mutate.mockResolvedValueOnce({kind: 'problem', problem: {type: 'https://pinpop.example/problems/saved-place-course', title: 'Saved place course request failed', code: 'SCHEDULE_REVISION_CONFLICT', status: 409, retryable: false}} as never);
  await f.controller.save(); const original = f.controller.getSnapshot().draft!;
  f.store.detail = {...f.store.detail, schedule: {...f.store.detail.schedule, revision: 2}}; await f.controller.reconcile();
  expect(f.controller.getSnapshot().draft).toMatchObject({name: '작성 중', revision: 2, stops: original.stops}); await f.controller.save();
  expect(f.mutate.mock.calls[1]![0].request.headers['X-PinPop-Expected-Revision']).toBe('2');
  await f.controller.load(f.store.detail.schedule.scheduleId); f.controller.editDetail(true); await f.controller.save();
  expect(f.mutate.mock.calls[2]![0]).toMatchObject({action: 'CREATE_DAY_ITINERARY', scheduleId: undefined, expectedRevision: null}); expect(f.recommend).not.toHaveBeenCalled();
});
it('a newer detail read supersedes a delayed earlier schedule without dropping the second read', async () => {
  const f = nativeDayFixture(NativeDayController); let resolve!: (value: Awaited<ReturnType<typeof f.port.read>>) => void;
  f.read.mockImplementationOnce(() => new Promise(done => {resolve = done;})); const old = f.controller.load('first');
  const newer = {...f.store.detail, schedule: {...f.store.detail.schedule, scheduleId: 'second'}}; f.read.mockResolvedValueOnce({kind: 'success', value: newer});
  await f.controller.load('second'); resolve({kind: 'success', value: f.store.detail}); expect(await old).toBeNull();
  expect(f.controller.getSnapshot().detail?.schedule.scheduleId).toBe('second'); expect(f.read).toHaveBeenCalledTimes(2);
});
it('resets external consent on changed input and includes explicit confirmations for the DAY follow-up', async () => {
  const f = nativeDayFixture(NativeDayController); f.controller.input({scope: 'MY_PLACES', query: '식당'}); await f.controller.recommend(undefined, true);
  expect(f.recommend.mock.calls[0]![0].allowExternal).toBe(true); f.controller.input({region: '다른 지역'}); expect(f.controller.getSnapshot().input.allowExternal).toBe(false);
  f.store.next = {...dayResponse(), kind: 'PLACE', timetable: null}; await f.controller.recommend(); f.controller.toDay();
  expect(f.recommend.mock.calls.at(-1)![0]).toMatchObject({intent: 'DAY_ITINERARY', confirmedPlaces: [{source: 'OWNED'}, {source: 'OWNED'}]});
});


it.each([500, 503])('preserves the original itinerary receipt request across %s and a later pre-dispatch failure', async status => {
  const f = nativeDayFixture(NativeDayController); await f.controller.recommend();
  f.mutate.mockImplementationOnce(async (_snapshot, _signal, dispatched) => {dispatched(); return {kind: 'problem', problem: {code: status === 500 ? 'COURSE_INTERNAL_ERROR' : 'COURSE_TEMPORARILY_UNAVAILABLE', status, retryable: status === 503}} as never;});
  await f.controller.save(); const pending = f.controller.getSnapshot().pendingSave; expect(f.controller.getSnapshot().phase).toBe('unknown');
  f.mutate.mockResolvedValueOnce({kind: 'transport', reason: 'unavailable', outcomeUnknown: false}); await f.controller.save();
  expect(f.controller.getSnapshot().pendingSave).toBe(pending); expect(f.controller.getSnapshot().phase).toBe('unknown');
  await f.controller.save(); expect(f.mutate.mock.calls.map(call => call[0])).toEqual([pending, pending, pending]);
});
it('keeps a card key/body across a server failure and a later Auth-required result', async () => {
  const f = nativeDayFixture(NativeDayController); f.store.next = dayResponse([externalDayItem()]); await f.controller.recommend();
  f.save.mockResolvedValueOnce({kind: 'problem', problem: {code: 'UNAVAILABLE', status: 503, retryable: true}}); await f.controller.save();
  const pending = f.controller.getSnapshot().pendingCard; expect(f.controller.getSnapshot().phase).toBe('unknown');
  f.save.mockResolvedValueOnce({kind: 'auth-required'}); await f.controller.save(); expect(f.controller.getSnapshot().pendingCard).toBe(pending);
  await f.controller.save(); expect(f.proof).toHaveBeenCalledOnce(); expect(f.save.mock.calls.map(call => call.slice(0, 2))).toEqual(Array(3).fill([pending!.body, pending!.key]));
});
it('copies active stops from a schedule with a removed placeholder without changing the original', async () => {
  const f = nativeDayFixture(NativeDayController), original = f.store.detail;
  f.store.detail = {...original, schedule: {...original.schedule, course: {...original.schedule.course, canSchedule: false, stops: original.schedule.course.stops.map((stop, i) => i ? {...stop, availability: 'REMOVED', place: null} : stop)}}};
  await f.controller.load(original.schedule.scheduleId); f.controller.editDetail(true);
  expect(f.controller.getSnapshot().draft!.items).toHaveLength(1); expect(f.controller.getSnapshot().draft!.stops[0]!.travelMinutesToNext).toBe(0);
  await f.controller.save(); expect(f.mutate.mock.calls[0]![0].action).toBe('CREATE_DAY_ITINERARY'); expect(f.store.detail.schedule.course.stops).toHaveLength(2);
});
it('keeps legacy REUSABLE schedule read readiness and an edited date through revision-conflict recovery', async () => {
  const {nativeCourseFixture, featureProblem, tick} = await import('./course-test-fixtures');
  const f = nativeDayFixture(NativeDayController); f.store.detail = {...f.store.detail, kind: 'REUSABLE', timetable: null};
  const mutation = vi.fn().mockResolvedValueOnce(featureProblem('COURSE_REVISION_CONFLICT')).mockImplementation(async (snapshot: any) => ({kind: 'success', value: {schemaVersion: 'saved-place-course.neutral.v2', dataEpoch: DAY_CONTEXT.dataEpoch, action: 'UPDATE_SCHEDULE', result: {courseId: snapshot.courseId, scheduleId: snapshot.targetId, revision: snapshot.expectedRevision + 1}}}));
  const legacy = nativeCourseFixture({day: f.port, mutate: mutation}); await tick(); const id = f.store.detail.schedule.scheduleId;
  await legacy.controller.loadSchedule(id); legacy.controller.editSchedule(id); legacy.controller.setScheduleTime('13:00');
  f.store.detail = {...f.store.detail, schedule: {...f.store.detail.schedule, revision: 2}};
  await legacy.controller.saveSchedule(); await tick(); expect(legacy.controller.getSnapshot().reads.schedule).toBe('ready');
  expect(legacy.controller.getSnapshot().scheduleDraft!.startTime).toBe('13:00'); await legacy.controller.saveSchedule();
  expect(mutation).toHaveBeenCalledTimes(2); expect(mutation.mock.calls[1]![0].headers['X-PinPop-Expected-Revision']).toBe('2'); legacy.controller.dispose();
});
it('waits for the schedule kind before a cached row opens its editing screen', async () => {
  const {nativeCourseFixture, tick} = await import('./course-test-fixtures'); const f = nativeDayFixture(NativeDayController);
  const legacy = nativeCourseFixture({day: f.port}); await tick(); const id = legacy.store.schedules[0]!.scheduleId;
  f.store.detail = {...f.store.detail, schedule: {...f.store.detail.schedule, scheduleId: id}};
  let release!: (value: Awaited<ReturnType<typeof f.port.read>>) => void; f.read.mockImplementationOnce(() => new Promise(done => {release = done;}));
  legacy.controller.editSchedule(id); expect(legacy.controller.getSnapshot().scheduleDraft).toBeNull();
  release({kind: 'success', value: f.store.detail}); await tick(); expect(legacy.controller.getSnapshot().view).toEqual({kind: 'schedule', scheduleId: id});
  expect(legacy.controller.getSnapshot().day.draft?.scheduleId).toBe(id); expect(legacy.controller.getSnapshot().scheduleDraft).toBeNull(); legacy.controller.dispose();
});

it('lets a branch confirmation be changed and carries only the remaining explicit selections into another recommendation', async () => {
  const f = nativeDayFixture(NativeDayController); await f.controller.recommend(); const first = ownedDayItem(), second = ownedDayItem(1);
  f.controller.confirm(first); f.controller.confirm(second); expect(f.controller.isConfirmed(first)).toBe(true);
  f.controller.confirm(first); expect(f.controller.isConfirmed(first)).toBe(false); await f.controller.recommend();
  expect(f.recommend.mock.calls.at(-1)![0].confirmedPlaces).toEqual([{source: 'OWNED', cardId: second.cardId}]);
});
it('allows an unknown draft to be resumed from the home screen without a new recommendation', async () => {
  const {nativeCourseFixture, tick} = await import('./course-test-fixtures'); const f = nativeDayFixture(NativeDayController);
  const parent = nativeCourseFixture({day: f.port}); await tick(); parent.controller.openRecommendation(); await tick();
  await parent.controller.day.recommend(); f.mutate.mockResolvedValueOnce({kind: 'transport', reason: 'network', outcomeUnknown: true});
  await parent.controller.day.save(); parent.controller.returnFromOperation(); expect(parent.controller.getSnapshot().view.kind).toBe('home');
  parent.controller.resumeDraft(); expect(parent.controller.getSnapshot().view.kind).toBe('recommendation-result');
  expect(parent.controller.getSnapshot().day.phase).toBe('unknown'); await parent.controller.day.save(); expect(f.recommend).toHaveBeenCalledOnce(); parent.controller.dispose();
});

it.each(['course', 'schedule'] as const)('resumes an unknown manual %s before a retained recommendation query', async target => {
  const {nativeCourseFixture, CARD_IDS, tick} = await import('./course-test-fixtures');
  const f = nativeDayFixture(NativeDayController), parent = nativeCourseFixture({day: f.port}); await tick();
  parent.controller.openRecommendation(); await tick(); parent.controller.day.input({query: '성수에서 하루 보내기'});
  parent.controller.switchCreationMethod('manual'); await tick();
  CARD_IDS.forEach(id => parent.controller.togglePlace(id)); parent.controller.showOrder(); parent.controller.setCourseName('직접 고른 코스');
  if (target === 'schedule') await parent.controller.saveCourse();
  parent.store.nextMutation.push({kind: 'transport', reason: 'network', outcomeUnknown: true});
  if (target === 'course') await parent.controller.saveCourse(); else await parent.controller.saveSchedule();
  const before = parent.controller.getSnapshot(); expect(before.operation.phase).toBe('unknown');
  parent.controller.returnFromOperation(); parent.controller.resumeDraft();
  expect(parent.controller.getSnapshot().view.kind).toBe(target === 'course' ? 'order' : 'date');
  expect(parent.controller.getSnapshot().courseDraft).toBe(before.courseDraft); expect(parent.controller.getSnapshot().scheduleDraft).toBe(before.scheduleDraft);
  expect(parent.controller.getSnapshot().day.input.query).toBe('성수에서 하루 보내기');
  await parent.controller.retryMutation(); expect(parent.mutate.mock.calls.at(-1)![0]).toBe(before.operation.snapshot);
  expect(f.recommend).not.toHaveBeenCalled(); parent.controller.dispose();
});

it('prioritizes an actual day draft over retained manual selections when resuming', async () => {
  const {nativeCourseFixture, CARD_IDS, tick} = await import('./course-test-fixtures');
  const f = nativeDayFixture(NativeDayController), parent = nativeCourseFixture({day: f.port}); await tick();
  parent.controller.createCourse(); await tick(); parent.controller.togglePlace(CARD_IDS[0]);
  await parent.controller.day.recommend(); const draft = parent.controller.getSnapshot().day.draft;
  parent.controller.returnFromOperation(); parent.controller.resumeDraft();
  expect(parent.controller.getSnapshot().view.kind).toBe('recommendation-result'); expect(parent.controller.getSnapshot().day.draft).toBe(draft);
  expect(parent.controller.getSnapshot().courseDraft!.cardIds).toEqual([CARD_IDS[0]]); parent.controller.dispose();
});

it.each(['course', 'schedule'] as const)('keeps day schedule reads active immediately after a manual %s save', async target => {
  const {nativeCourseFixture, CARD_IDS, tick} = await import('./course-test-fixtures');
  const f = nativeDayFixture(NativeDayController), parent = nativeCourseFixture({day: f.port}); await tick();
  parent.controller.createCourse(); await tick(); CARD_IDS.forEach(id => parent.controller.togglePlace(id)); parent.controller.showOrder(); parent.controller.setCourseName('직접 고른 코스');
  await parent.controller.saveCourse(); if (target === 'schedule') await parent.controller.saveSchedule(); await tick();
  expect(parent.controller.getSnapshot().operation.phase).toBe('saved');
  f.read.mockClear(); parent.controller.openSchedule(f.store.detail.schedule.scheduleId); await tick();
  expect(f.read).toHaveBeenCalledOnce(); expect(parent.controller.getSnapshot().reads.schedule).toBe('ready');
  expect(parent.controller.getSnapshot().scheduleDetails[f.store.detail.schedule.scheduleId]).toEqual(f.store.detail.schedule); parent.controller.dispose();
});

it.each(['background', 'hidden'] as const)('keeps day reads inactive after %s cleanup', async context => {
  const {nativeCourseFixture, tick} = await import('./course-test-fixtures');
  const f = nativeDayFixture(NativeDayController), parent = nativeCourseFixture({day: f.port}); await tick();
  parent.controller.setContext(1, context !== 'background', context !== 'hidden');
  expect(await parent.controller.day.load(f.store.detail.schedule.scheduleId)).toBeNull(); expect(f.read).not.toHaveBeenCalled(); parent.controller.dispose();
});

it('preserves a new copied itinerary and its edits when the original schedule is refreshed on foreground return', async () => {
  const f = nativeDayFixture(NativeDayController), id = f.store.detail.schedule.scheduleId;
  await f.controller.load(id); f.controller.editDetail(true); f.controller.edit({name: '복사 중인 하루'}); f.controller.arrival(1, '14:00');
  const draft = f.controller.getSnapshot().draft; f.controller.setContext(false); f.controller.setContext(true); await f.controller.load(id);
  expect(f.controller.getSnapshot().draft).toBe(draft); expect(f.controller.getSnapshot().draft!.scheduleId).toBeUndefined(); expect(f.controller.getSnapshot().draft!.name).toBe('복사 중인 하루');
  await f.controller.save(); expect(f.mutate.mock.calls[0]![0].action).toBe('CREATE_DAY_ITINERARY');
  expect(JSON.parse(f.mutate.mock.calls[0]![0].request.body).stops[1].arrivalTime).toBe('14:00');
});

it('keeps saved places\' stored locations when a saved day is edited so the route map can place them', async () => {
  const f = nativeDayFixture(NativeDayController); await f.controller.load(f.store.detail.schedule.scheduleId); f.controller.editDetail();
  expect(f.controller.getSnapshot().draft?.items.map(item => item.coordinate)).toEqual([
    {lat: 37.5666103, lng: 126.9873882, kind: 'NAVER_POI'}, {lat: 37.5666103, lng: 126.9873882, kind: 'NAVER_POI'}]);
  expect(f.controller.getSnapshot().draft?.stops).toEqual(f.store.detail.timetable!.stops.map(stop => ({...stop, candidateId: stop.cardId})));
});

it('reads a coordinate only from a located saved Naver place', () => {
  expect(savedPlaceCoordinate({location: {longitude: '127.0001', latitude: '37.5001'}, coordinateKind: 'ADDRESS_GEOCODE'})).toEqual({lat: 37.5001, lng: 127.0001, kind: 'ADDRESS_GEOCODE'});
  expect(savedPlaceCoordinate({location: null, coordinateKind: null})).toBeNull();
  expect(savedPlaceCoordinate({displayName: '내 장소', address: {kind: 'USER_CONFIRMED', displayLabel: '서울'}})).toBeNull();
  expect(savedPlaceCoordinate(null)).toBeNull();
  expect(savedPlaceCoordinate({location: {longitude: 'east', latitude: '37.5'}, coordinateKind: 'NAVER_POI'})).toBeNull();
});

it('estimates the edge a copy creates around a removed stop from the remaining stops\' saved coordinates', async () => {
  const { parseDayItineraryDetail, estimateDayWalkingMinutes } = await import('@pinpop/shared/day-itinerary');
  const f = nativeDayFixture(NativeDayController), base = f.store.detail;
  const { default: wire } = await import('../../../../../packages/shared/src/saved-place-course/fixtures/neutral-course-wire.json');
  const stops = wire.schedule.course.stops.slice(0, 3);
  const detail = parseDayItineraryDetail({schemaVersion: 'pinpop-day-itinerary-detail.v1', kind: 'DAY_ITINERARY',
    schedule: {...wire.schedule, plannedForDate: base.schedule.plannedForDate, startTime: '10:00', course: {...wire.schedule.course, stops}},
    timetable: {version: 1, stops: stops.map((stop, i) => ({cardId: stop.cardId, arrivalTime: `1${i}:00`, stayMinutes: 30, travelMinutesToNext: i === 2 ? 0 : 30}))}});
  f.store.detail = {...detail, schedule: {...detail.schedule, course: {...detail.schedule.course, canSchedule: false,
    stops: detail.schedule.course.stops.map((stop, i) => i === 1 ? {...stop, availability: 'REMOVED', place: null} : stop)}}} as typeof detail;
  await f.controller.load(detail.schedule.scheduleId); f.controller.editDetail(true);
  const draft = f.controller.getSnapshot().draft!;
  expect(draft.items.map(item => item.cardId)).toEqual([stops[0]!.cardId, stops[2]!.cardId]);
  expect(draft.stops[0]!.travelMinutesToNext).toBe(estimateDayWalkingMinutes(draft.items[0]!.coordinate, draft.items[1]!.coordinate));
  expect(draft.stops[0]!.travelMinutesToNext).not.toBe(estimateDayWalkingMinutes(null, null));
});
