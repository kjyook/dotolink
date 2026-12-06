import { describe, expect, it, vi } from 'vitest';
vi.mock('../auth', async () => ({ ...await import('../auth/course-schedule-request/request'), ...await import('../auth/course-schedule-request/contract'),
  ...await import('../auth/recommendation-request/contract'), ...await import('../auth/recommendation-preference-request/contract') }));
import { CARD_IDS, nativeCourseFixture, tick } from './course-test-fixtures';
import type { NativeCoursePetSeed } from './course-controller';
import { NativeDayController } from './day-itinerary-controller';
import { nativeDayFixture } from './day-itinerary-test-fixtures';

const placesSeed: NativeCoursePetSeed = {
  kind: 'COURSE_FROM_PLACES',
  key: 'pet-1',
  places: [
    { cardId: CARD_IDS[1], displayName: '두 번째', address: '서울' },
    { cardId: CARD_IDS[0], displayName: '첫 번째', address: null },
  ],
};

describe('pet schedule handoff (squirrel-pet-companion R11)', () => {
  it('waits until the queue is ready, then opens the order screen with the pet places and writes nothing', async () => {
    const f = nativeCourseFixture();
    f.controller.setContext(1, true, false);
    expect(f.controller.applyPetSeed(placesSeed)).toBe('not-ready');
    f.controller.setContext(1, true, true);
    await tick();
    expect(f.controller.applyPetSeed(placesSeed)).toBe('applied');
    const state = f.controller.getSnapshot();
    expect(state.view).toEqual({ kind: 'order' });
    expect(state.courseDraft?.cardIds).toEqual([CARD_IDS[1], CARD_IDS[0]]);
    expect(state.previews[CARD_IDS[1]]).toMatchObject({ displayName: '두 번째', address: '서울' });
    expect(f.mutate).not.toHaveBeenCalled();
  });

  it('only opens the day entry without prefilling when day mode is off', async () => {
    const f = nativeCourseFixture();
    await tick();
    expect(f.controller.applyPetSeed({ kind: 'DAY_QUERY', key: 'pet-2', query: '주말 데이트 코스 짜줘', plannedForDate: '2026-11-28' })).toBe('applied');
    const state = f.controller.getSnapshot();
    expect(state.recommendation.input.query).not.toBe('주말 데이트 코스 짜줘');
    expect(f.mutate).not.toHaveBeenCalled();
  });

  it('refuses the seed while another draft exists', async () => {
    const f = nativeCourseFixture();
    await tick();
    f.controller.createCourse();
    expect(f.controller.applyPetSeed(placesSeed)).toBe('busy');
  });

  it('notifies the pet once after the user saves the course and the schedule', async () => {
    const f = nativeCourseFixture();
    await tick();
    const created = vi.fn();
    f.controller.setPetScheduleCreatedListener(created);
    expect(f.controller.applyPetSeed(placesSeed)).toBe('applied');
    f.controller.setCourseName('펫이 고른 곳');
    await f.controller.saveCourse();
    await tick();
    expect(f.controller.getSnapshot().view).toEqual({ kind: 'date' });
    expect(created).not.toHaveBeenCalled();
    await f.controller.saveSchedule();
    await tick();
    expect(created).toHaveBeenCalledTimes(1);
    expect(created).toHaveBeenCalledWith('pet-1');
  });

  it('forgets the seed when the owner changes', async () => {
    const f = nativeCourseFixture();
    await tick();
    const created = vi.fn();
    f.controller.setPetScheduleCreatedListener(created);
    expect(f.controller.applyPetSeed(placesSeed)).toBe('applied');
    f.store.owner = 2;
    f.controller.setContext(2, true, true);
    await tick();
    f.controller.createCourse();
    CARD_IDS.forEach((id) => f.controller.togglePlace(id));
    f.controller.showOrder();
    f.controller.setCourseName('다른 사람의 코스');
    await f.controller.saveCourse();
    await f.controller.saveSchedule();
    await tick();
    expect(created).not.toHaveBeenCalled();
  });

  it('forgets the seed when the user discards the draft', async () => {
    const f = nativeCourseFixture();
    await tick();
    const created = vi.fn();
    f.controller.setPetScheduleCreatedListener(created);
    f.controller.applyPetSeed(placesSeed);
    f.controller.discardAndReturn();
    f.controller.createCourse();
    CARD_IDS.forEach((id) => f.controller.togglePlace(id));
    f.controller.showOrder();
    f.controller.setCourseName('직접 만든 코스');
    await f.controller.saveCourse();
    await f.controller.saveSchedule();
    await tick();
    expect(created).not.toHaveBeenCalled();
  });
});

describe('pet new-place recommendation prefill (pet-ai-recommend-handoff R5)', () => {
  const placeSeed: NativeCoursePetSeed = { kind: 'PLACE_QUERY', key: 'pet-new', query: '해운대 맛집 추천해줘', region: '해운대', plannedForDate: '2026-11-28' };
  const dayCourse = () => {
    const day = nativeDayFixture(NativeDayController);
    return { day, f: nativeCourseFixture({ day: day.port }) };
  };

  it('fills the day input with ALL_PLACES, the region and the date, keeps allowExternal off and sends nothing', async () => {
    const { day, f } = dayCourse();
    await tick();
    expect(f.controller.applyPetSeed(placeSeed)).toBe('applied');
    expect(f.controller.getSnapshot().day.input).toMatchObject({
      query: '해운대 맛집 추천해줘', scope: 'ALL_PLACES', region: '해운대', plannedForDate: '2026-11-28', allowExternal: false,
    });
    expect(day.recommend).not.toHaveBeenCalled();
    expect(f.mutate).not.toHaveBeenCalled();
  });

  it('leaves the region as it was when the question had none', async () => {
    const { f } = dayCourse();
    await tick();
    expect(f.controller.applyPetSeed({ ...placeSeed, region: null, plannedForDate: null })).toBe('applied');
    const input = f.controller.getSnapshot().day.input;
    expect(input).toMatchObject({ query: '해운대 맛집 추천해줘', scope: 'ALL_PLACES', region: '', allowExternal: false });
    expect(input.plannedForDate).toBeUndefined();
  });

  it('is busy like DAY_QUERY while a day query is already typed or another draft exists', async () => {
    const { f } = dayCourse();
    await tick();
    f.controller.day.input({ query: '직접 쓰던 질문' });
    expect(f.controller.applyPetSeed(placeSeed)).toBe('busy');
    const other = dayCourse();
    await tick();
    other.f.controller.createCourse();
    expect(other.f.controller.applyPetSeed(placeSeed)).toBe('busy');
  });

  it('notifies the pet once after the user asks for the recommendation and saves the day', async () => {
    const { day, f } = dayCourse();
    await tick();
    const created = vi.fn();
    f.controller.setPetScheduleCreatedListener(created);
    expect(f.controller.applyPetSeed(placeSeed)).toBe('applied');
    await f.controller.day.recommend();
    expect(day.recommend).toHaveBeenCalledOnce();
    expect(created).not.toHaveBeenCalled();
    f.controller.day.start('12:00');
    await f.controller.day.save();
    await tick();
    expect(created).toHaveBeenCalledTimes(1);
    expect(created).toHaveBeenCalledWith('pet-new');
  });
});
