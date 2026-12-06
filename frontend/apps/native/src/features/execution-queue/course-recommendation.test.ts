import { afterEach, describe, expect, it, vi } from 'vitest';
vi.mock('../auth', async () => ({ ...(await import('../auth/course-schedule-request/contract')), ...(await import('../auth/recommendation-request/contract')), ...(await import('../auth/recommendation-preference-request/contract')) }));
import type { NativeRecommendationInput, NativeRecommendationResult } from '../auth';
import { CARD_IDS, COURSE_ID, NOW, nativeCourseFixture, featureProblem, tick } from './course-test-fixtures';
import { recommendationCanCreateCourse } from './course-recommendation';

const answer = (scope: NativeRecommendationInput['scope'] = 'MY_PLACES', count = 2): NativeRecommendationResult => ({ kind: 'success', value: {
  scope, mode: 'COURSE', status: 'READY', method: 'SIMILARITY', items: Array.from({ length: count }, (_, index) => ({
    placeId: `10000000-0000-4000-8000-00000000000${index + 1}`, cardId: CARD_IDS[index] ?? '19500000-0000-4000-8000-000000000013',
    placeName: '장소 ' + (index + 1), address: index === 0 ? null : '마포구', reason: '느긋한 하루에 어울려요.',
  })),
} });
const pending = () => {
  let resolve!: (result: NativeRecommendationResult) => void;
  const promise = new Promise<NativeRecommendationResult>(done => { resolve = done; });
  return { promise, resolve };
};
const enter = async (f: ReturnType<typeof nativeCourseFixture>) => { f.controller.openRecommendation(); await tick(); f.controller.setRecommendationInput({ query: '  느긋한 하루 🌰  ', region: ' 마포구 ' }); };
afterEach(() => vi.useRealTimers());

describe('recommendation through the existing course controller', () => {
  it('keeps both forms across method switches and applies a result only on explicit continuation', async () => {
    const recommend = vi.fn(async () => answer('MY_PLACES', 1));
    const f = nativeCourseFixture({ recommend }); await enter(f);
    f.controller.setRecommendationFiltersExpanded(true);
    const input = f.controller.getSnapshot().recommendation.input;
    f.controller.switchCreationMethod('manual'); await tick();
    f.controller.togglePlace(CARD_IDS[1]); f.controller.setCourseName('작성 중인 이름');
    const draft = f.controller.getSnapshot().courseDraft;
    f.controller.switchCreationMethod('recommendation');
    expect(f.controller.getSnapshot()).toMatchObject({ view: { kind: 'recommendation' }, courseDraft: draft,
      recommendation: { input, filtersExpanded: true } });
    expect(recommend).not.toHaveBeenCalled();
    await f.controller.requestRecommendation();
    expect(f.controller.getSnapshot().courseDraft).toEqual(draft);
    expect(f.controller.backKind()).toBe('inside'); f.controller.back();
    expect(f.controller.getSnapshot().courseDraft).toEqual(draft);
    f.controller.switchCreationMethod('manual'); await tick();
    expect(f.controller.getSnapshot().courseDraft).toEqual(draft);
    f.controller.switchCreationMethod('recommendation'); await f.controller.requestRecommendation();
    f.controller.createCourseFromRecommendation();
    expect(f.controller.getSnapshot()).toMatchObject({ view: { kind: 'order' },
      courseDraft: { name: '작성 중인 이름', cardIds: [CARD_IDS[0]] } });
    expect(f.mutate).not.toHaveBeenCalled();
    f.controller.discardAndReturn();
    expect(f.controller.getSnapshot().recommendation.input.query).toBe('');
    expect(f.controller.getSnapshot().courseDraft).toBeNull(); f.controller.dispose();
  });
  it('cancels a pending recommendation when choosing manually and rejects its late completion', async () => {
    const deferred = pending(), recommend = vi.fn((_input, signal) => deferred.promise);
    const f = nativeCourseFixture({ recommend }); await enter(f);
    const request = f.controller.requestRecommendation(); f.controller.switchCreationMethod('manual'); await tick();
    f.controller.togglePlace(CARD_IDS[1]);
    expect(recommend.mock.calls[0]![1].aborted).toBe(true);
    deferred.resolve(answer()); await request;
    expect(f.controller.getSnapshot()).toMatchObject({ view: { kind: 'places' }, courseDraft: { cardIds: [CARD_IDS[1]] },
      recommendation: { value: null, input: { query: '  느긋한 하루 🌰  ' } } });
    f.controller.switchCreationMethod('recommendation'); expect(recommend).toHaveBeenCalledOnce();
    f.store.owner = 2; f.controller.setContext(2, true, true);
    expect(f.controller.getSnapshot().courseDraft).toBeNull();
    expect(f.controller.getSnapshot().recommendation.input.query).toBe(''); f.controller.dispose();
  });
  it('retains the cooldown across methods without blocking manual selection', async () => {
    const recommend = vi.fn(async (): Promise<NativeRecommendationResult> => ({ kind: 'limited', retryNotBeforeEpochMs: NOW + 60_000 }));
    const f = nativeCourseFixture({ recommend }); await enter(f); await f.controller.requestRecommendation();
    f.controller.switchCreationMethod('manual'); await tick(); f.controller.togglePlace(CARD_IDS[0]);
    f.controller.switchCreationMethod('recommendation'); await f.controller.requestRecommendation();
    expect(recommend).toHaveBeenCalledOnce(); expect(f.controller.getSnapshot().courseDraft?.cardIds).toEqual([CARD_IDS[0]]);
    f.controller.dispose();
  });
  it('cannot replace an existing course or an unresolved save through method switching', async () => {
    const f = nativeCourseFixture({ recommend: async () => answer() }); await tick();
    f.controller.openCourse(COURSE_ID); await tick(); f.controller.editCourse(COURSE_ID); f.controller.showPlaces();
    const existing = f.controller.getSnapshot(); f.controller.switchCreationMethod('recommendation');
    expect(f.controller.getSnapshot()).toBe(existing);
    f.controller.discardAndReturn(); f.controller.createCourse(); await tick(); f.controller.togglePlace(CARD_IDS[0]);
    f.controller.setCourseName('처리 중인 코스'); f.store.nextMutation.push('lost-success'); await f.controller.saveCourse();
    expect(f.controller.getSnapshot().operation.phase).toBe('unknown');
    const pendingSave = f.controller.getSnapshot(); f.controller.switchCreationMethod('recommendation'); f.controller.switchCreationMethod('manual');
    expect(f.controller.getSnapshot()).toBe(pendingSave); f.controller.dispose();
  });
  it.each(['MY_PLACES', 'ALL_PLACES'] as const)('hands off %s exact cards without loading a fake library, saves only on explicit action, then requires a date', async scope => {
    const recommend = vi.fn(async () => answer(scope));
    const f = nativeCourseFixture({ recommend }); await tick(); await enter(f);
    f.controller.setRecommendationInput({ scope }); await f.controller.requestRecommendation();
    expect(recommend).toHaveBeenCalledExactlyOnceWith({ scope, query: '느긋한 하루 🌰', region: '마포구', category: 'CAFE' }, expect.any(AbortSignal));
    expect(f.controller.getSnapshot().recommendation.value?.items).toHaveLength(2);
    expect(f.library).not.toHaveBeenCalled(); expect(f.mutate).not.toHaveBeenCalled();
    f.controller.createCourseFromRecommendation();
    expect(f.controller.getSnapshot()).toMatchObject({ view: { kind: 'order' }, library: [], courseDraft: { name: '', cardIds: CARD_IDS } });
    expect(f.controller.getSnapshot().recommendation.value).toBeNull();
    await f.controller.saveCourse(); expect(f.mutate).not.toHaveBeenCalled();
    f.controller.setCourseName('내가 정한 이름'); f.controller.movePlace(CARD_IDS[1], 0);
    await f.controller.saveCourse(); await tick();
    expect(JSON.parse(f.mutate.mock.calls[0]![0].body!)).toEqual({ name: '내가 정한 이름', cardIds: [CARD_IDS[1], CARD_IDS[0]] });
    expect(f.controller.getSnapshot().view.kind).toBe('date');
    f.controller.setScheduleDate(''); await f.controller.saveSchedule(); expect(f.mutate).toHaveBeenCalledTimes(1);
    f.controller.setScheduleDate('2026-10-04'); f.controller.setScheduleTime(null); await f.controller.saveSchedule();
    expect(JSON.parse(f.mutate.mock.calls[1]![0].body!).startTime).toBeNull(); f.controller.dispose();
  });
  it.each([1, 2, 3])('preserves %i response items without filling the result', async count => {
    const f = nativeCourseFixture({ recommend: async () => answer('MY_PLACES', count) }); await enter(f); await f.controller.requestRecommendation();
    expect(f.controller.getSnapshot().recommendation.value?.items).toHaveLength(count); f.controller.dispose();
  });
  it.each(['null', 'duplicate'] as const)('does not drop %s card mappings or invent a course', async kind => {
    const result = answer(); if (result.kind !== 'success') throw new Error();
    const value = { ...result.value, items: result.value.items.map((item, index) => index === 1 ? { ...item, cardId: kind === 'null' ? null : CARD_IDS[0] } : item) } as typeof result.value;
    const f = nativeCourseFixture({ recommend: async () => ({ kind: 'success', value }) }); await enter(f); await f.controller.requestRecommendation();
    expect(recommendationCanCreateCourse(value)).toBe(false); f.controller.createCourseFromRecommendation();
    expect(f.controller.getSnapshot().courseDraft).toBeNull(); expect(f.controller.getSnapshot().recommendation.value?.items).toHaveLength(2);
    f.controller.recommendationConditions('MY_PLACES'); expect(f.controller.getSnapshot().recommendation.input.query).toBe('  느긋한 하루 🌰  ');
    expect(f.mutate).not.toHaveBeenCalled(); f.controller.dispose();
  });
  it.each(['conditions', 'background', 'leave', 'owner', 'epoch', 'dispose'] as const)('rejects a late completion after %s and blocks duplicate submit', async boundary => {
    const deferred = pending(), recommend = vi.fn(() => deferred.promise); let epoch = 1;
    const f = nativeCourseFixture({ recommend, principalEpoch: () => epoch }); await enter(f);
    const request = f.controller.requestRecommendation(); await f.controller.requestRecommendation();
    expect(recommend).toHaveBeenCalledOnce(); const snapshot = f.controller.getSnapshot().recommendation;
    if (boundary === 'conditions') f.controller.recommendationConditions();
    if (boundary === 'background') f.controller.setContext(1, false, false);
    if (boundary === 'leave') f.controller.discardAndReturn();
    if (boundary === 'owner') { f.store.owner = 2; f.controller.setContext(2, true, true); }
    if (boundary === 'epoch') { epoch = 2; f.controller.setContext(1, true, true, true, 2); }
    if (boundary === 'dispose') f.controller.dispose();
    deferred.resolve(answer()); await request;
    expect(f.controller.getSnapshot().recommendation.value).toBeNull(); expect(f.mutate).not.toHaveBeenCalled();
    if (boundary === 'conditions') expect(f.controller.getSnapshot().recommendation.input).toEqual(snapshot.input);
    f.controller.dispose();
  });
  it('replaces a cancelled generation only through another explicit submit', async () => {
    const old = pending(), recommend = vi.fn().mockReturnValueOnce(old.promise).mockResolvedValue(answer('ALL_PLACES', 1));
    const f = nativeCourseFixture({ recommend }); await enter(f); const first = f.controller.requestRecommendation();
    f.controller.recommendationConditions('ALL_PLACES'); expect(recommend).toHaveBeenCalledOnce();
    await f.controller.requestRecommendation(); old.resolve(answer()); await first;
    expect(f.controller.getSnapshot().recommendation.value?.scope).toBe('ALL_PLACES');
    expect(f.controller.getSnapshot().recommendation.value?.items).toHaveLength(1); f.controller.dispose();
  });
  it.each([
    [{ kind: 'success', value: { scope: 'MY_PLACES', mode: 'COURSE', status: 'EMPTY', items: [] } }, 'empty'],
    [{ kind: 'unavailable' }, 'unavailable'], [{ kind: 'transport', reason: 'timeout' }, 'error'],
    [{ kind: 'auth-required' }, 'auth'], [{ kind: 'limited', retryNotBeforeEpochMs: null }, 'limited'],
  ] as const)('keeps input and requires explicit retry for %j', async (result, phase) => {
    const recommend = vi.fn(async () => result as NativeRecommendationResult);
    const f = nativeCourseFixture({ recommend }); await enter(f); const input = f.controller.getSnapshot().recommendation.input;
    await f.controller.requestRecommendation(); await tick(); expect(recommend).toHaveBeenCalledOnce();
    expect(f.controller.getSnapshot().recommendation).toMatchObject({ input, phase });
    f.controller.recommendationConditions(); expect(recommend).toHaveBeenCalledOnce(); f.controller.dispose();
  });
  it('keeps a valid cooldown through input changes without inventing a delay or auto retry', async () => {
    let now = NOW;
    const recommend = vi.fn(async (): Promise<NativeRecommendationResult> => ({ kind: 'limited', retryNotBeforeEpochMs: NOW + 60_000 }));
    const f = nativeCourseFixture({ recommend, now: () => now }); await enter(f); await f.controller.requestRecommendation();
    f.controller.recommendationConditions('ALL_PLACES'); f.controller.setRecommendationInput({ query: '새 질문' });
    await f.controller.requestRecommendation(); expect(recommend).toHaveBeenCalledOnce();
    f.controller.discardAndReturn(); await enter(f); await f.controller.requestRecommendation();
    expect(recommend).toHaveBeenCalledOnce();
    now += 60_000; await tick(); expect(recommend).toHaveBeenCalledOnce();
    await f.controller.requestRecommendation(); expect(recommend).toHaveBeenCalledTimes(2); f.controller.dispose();
  });
  it('uses the current neutral contract before any home projection arrives', async () => {
    const f = nativeCourseFixture({ recommend: async () => answer(), read: () => new Promise(() => {}), recommendationPlaceContract: () => 'neutral-v2' });
    await enter(f); await f.controller.requestRecommendation(); f.controller.createCourseFromRecommendation();
    f.controller.setCourseName('이름'); await f.controller.saveCourse();
    expect(f.mutate.mock.calls[0]![0].placeContract).toBe('neutral-v2'); expect(f.library).not.toHaveBeenCalled(); f.controller.dispose();
  });
  it.each(['COURSE_REQUEST_INVALID', 'COURSE_REVISION_CONFLICT'] as const)('preserves recommended draft after deletion-race/409 %s', async code => {
    const f = nativeCourseFixture({ recommend: async () => answer() }); await enter(f); await f.controller.requestRecommendation();
    f.controller.createCourseFromRecommendation(); f.controller.setCourseName('  내 이름  '); const draft = f.controller.getSnapshot().courseDraft;
    f.store.nextMutation.push(featureProblem(code)); await f.controller.saveCourse();
    expect(f.controller.getSnapshot().courseDraft).toEqual(draft); expect(f.controller.getSnapshot().operation.phase).toBe('definite'); f.controller.dispose();
  });
  it('replays the same immutable unknown save only on explicit retry, then follows its receipt', async () => {
    const f = nativeCourseFixture({ recommend: async () => answer() }); await enter(f); await f.controller.requestRecommendation();
    f.controller.createCourseFromRecommendation(); f.controller.setCourseName('보관할 이름'); f.store.nextMutation.push('lost-success');
    await f.controller.saveCourse(); const snapshot = f.mutate.mock.calls[0]![0];
    f.controller.setCourseName('바뀌면 안 되는 이름'); await f.controller.saveCourse(); expect(f.mutate).toHaveBeenCalledOnce();
    await f.controller.retryMutation(); await tick();
    expect(f.mutate.mock.calls[1]![0]).toBe(snapshot); expect(f.controller.getSnapshot().view.kind).toBe('date'); f.controller.dispose();
  });
});
