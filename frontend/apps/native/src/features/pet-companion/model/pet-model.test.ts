import { describe, expect, it } from 'vitest';

import { EMPTY_PET_SLOTS } from '../intent/pet-intent-contract';
import { PET_CHIPS, petTraceLine } from './pet-chips';
import { entryPetCard, extractionPetCards, visiblePetCards, type PetCard } from './pet-cards';
import { cardPlacement, clampPetPoint, petSafeRect, pointFromRatio, ratioFromPoint } from './pet-geometry';
import { addKstDays, daysSince, kstDate, msUntilNextKstDay, plannedDateForTime } from './pet-kst';
import { DEFAULT_PET_PREFERENCES, createPetPreferencesStore, parsePetPreferences, petResting } from './pet-preferences';

describe('pet KST dates', () => {
  // 2026-11-20T15:30Z is 2026-11-21 (Saturday) 00:30 KST.
  const saturdayKst = Date.parse('2026-11-20T15:30:00Z');
  const thursdayKst = Date.parse('2026-11-19T03:00:00Z');
  it('uses the Asia/Seoul calendar day', () => {
    expect(kstDate(saturdayKst)).toBe('2026-11-21');
    expect(addKstDays('2026-11-30', 1)).toBe('2026-12-01');
    // 00:30 KST → 23.5 hours to the next KST midnight; exactly midnight → a full day.
    expect(msUntilNextKstDay(saturdayKst)).toBe(23.5 * 3_600_000);
    expect(msUntilNextKstDay(Date.parse('2026-11-20T15:00:00Z'))).toBe(24 * 3_600_000);
  });
  it('maps time slots to planned dates', () => {
    expect(plannedDateForTime('TODAY', thursdayKst)).toBe('2026-11-19');
    expect(plannedDateForTime('TOMORROW', thursdayKst)).toBe('2026-11-20');
    expect(plannedDateForTime('THIS_WEEKEND', thursdayKst)).toBe('2026-11-21');
    expect(plannedDateForTime('NEXT_WEEKEND', thursdayKst)).toBe('2026-11-28');
    expect(plannedDateForTime('THIS_WEEKEND', saturdayKst)).toBe('2026-11-21');
    expect(plannedDateForTime(null, thursdayKst)).toBeNull();
    expect(daysSince('2026-11-10T00:00:00Z', Date.parse('2026-11-20T00:00:00Z'))).toBe(10);
  });
  // KST noon of each day in the week of Mon 2026-11-16 … Sun 2026-11-22.
  it.each([
    ['2026-11-16', '월', '2026-11-21', '2026-11-28'],
    ['2026-11-17', '화', '2026-11-21', '2026-11-28'],
    ['2026-11-18', '수', '2026-11-21', '2026-11-28'],
    ['2026-11-19', '목', '2026-11-21', '2026-11-28'],
    ['2026-11-20', '금', '2026-11-21', '2026-11-28'],
    ['2026-11-21', '토', '2026-11-21', '2026-11-28'],
    ['2026-11-22', '일', '2026-11-22', '2026-11-28'],
  ])('weekend slots on %s (%s): this %s, next %s, never in the past', (today, _label, thisWeekend, nextWeekend) => {
    const now = Date.parse(`${today}T03:00:00Z`);
    expect(plannedDateForTime('THIS_WEEKEND', now)).toBe(thisWeekend);
    expect(plannedDateForTime('NEXT_WEEKEND', now)).toBe(nextWeekend);
    expect(plannedDateForTime('NEXT_WEEKEND', now)! >= today).toBe(true);
  });
});

describe('pet geometry', () => {
  const rect = petSafeRect({ width: 360, height: 740, topBand: 100, bottomBand: 160, size: 78, margin: 8 })!;
  it('keeps the pet inside the safe area', () => {
    expect(rect).toEqual({ left: 8, top: 108, right: 274, bottom: 494 });
    expect(clampPetPoint({ x: -50, y: 900 }, rect)).toEqual({ x: 8, y: 494 });
    expect(petSafeRect({ width: 80, height: 100, topBand: 50, bottomBand: 50, size: 78, margin: 8 })).toBeNull();
  });
  it('stores positions as ratios and restores them', () => {
    const point = pointFromRatio({ x: 0.5, y: 0.25 }, rect);
    expect(ratioFromPoint(point, rect)).toEqual({ x: 0.5, y: 0.25 });
    expect(pointFromRatio(null, rect).x).toBe(rect.right);
  });
  it('flips cards below the pet when there is no room above', () => {
    expect(cardPlacement(400, 78, 174, 100)).toBe('above');
    expect(cardPlacement(150, 78, 174, 100)).toBe('below');
  });
  it('picks the roomier side when the stack fits on neither (short viewport)', () => {
    // 150pt above vs 60pt below for a 183pt stack: stay above and let the host trim it.
    expect(cardPlacement(258, 78, 183, 100, 404)).toBe('above');
    // 40pt above vs 200pt below: go below.
    expect(cardPlacement(148, 78, 300, 100, 434)).toBe('below');
    // Fits below while not above: below, as before.
    expect(cardPlacement(150, 78, 174, 100, 800)).toBe('below');
  });
});

describe('pet cards', () => {
  const row = (jobId: string, status: string, unread = true) => ({ jobId, status, unread, title: `링크 ${jobId}`, label: '장소를 골라주세요', action: status === 'READY' ? 'RESULT' as const : 'NONE' as const });
  it('projects progress and unread results without side effects', () => {
    const cards = extractionPetCards([row('a', 'PROCESSING'), row('b', 'READY'), row('c', 'READY', false), row('d', 'FAILED')]);
    expect(cards.map((card) => [card.key, card.kind, card.action.kind])).toEqual([
      ['progress:a', 'progress', 'open-notifications'],
      ['done:b', 'done', 'open-result'],
    ]);
  });
  it('builds the entry card only for pending action-required results', () => {
    expect(entryPetCard(0, 'x', true)).toBeNull();
    expect(entryPetCard(1, 'job:1', true)).toMatchObject({
      key: 'entry:job:1', title: '장소 후보가 기다려요', subtitle: '눌러서 알림에서 골라요', action: { kind: 'open-notifications' },
    });
    // NO_CANDIDATE or manual-search recovery: never the candidate wording.
    expect(entryPetCard(1, 'job:1', false)).toMatchObject({ title: '확인할 결과 1건이 있어요', subtitle: '눌러서 알림에서 확인해요' });
    expect(entryPetCard(2, 'job:2', true)).toMatchObject({
      key: 'entry:job:2', title: '확인할 결과 2건이 있어요', subtitle: '눌러서 알림에서 확인해요', action: { kind: 'open-notifications' },
    });
  });
  it('limits the stack to three with an overflow count and hides dismissed cards', () => {
    const cards: PetCard[] = ['1', '2', '3', '4', '5'].map((key) => ({ key, kind: 'info', title: key, subtitle: '', action: { kind: 'none' } }));
    expect(visiblePetCards(cards, new Set(['2']))).toEqual({ cards: [cards[0], cards[2], cards[3]], overflow: 1 });
  });
});

describe('pet chips and trace', () => {
  it('includes the unvisited recommendation chip with fixed intent and empty slots', () => {
    const chip = PET_CHIPS.find((entry) => entry.label === '안 가본 곳 중에 추천받기');
    expect(chip?.decision).toEqual({ intent: 'RECOMMEND_UNVISITED', slots: EMPTY_PET_SLOTS });
  });
  it('explains how the question was understood', () => {
    expect(petTraceLine('성수 카페 찾아줘', {
      intent: 'SEARCH_LIBRARY',
      slots: { ...EMPTY_PET_SLOTS, category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 2 } },
    }, 'rule')).toBe('이렇게 이해했어요: 보관함 찾기 · 카페 · 성수 (규칙)');
    expect(petTraceLine('x', { intent: 'RECOMMEND_UNVISITED', slots: EMPTY_PET_SLOTS }, 'chip')).toBe('이렇게 이해했어요: 안 가본 곳 추천 (버튼)');
    // A region the library q cannot carry is left out of the search and of the trace (R10).
    expect(petTraceLine('역 카페 찾아줘', {
      intent: 'SEARCH_LIBRARY',
      slots: { ...EMPTY_PET_SLOTS, category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 1 } },
    }, 'rule')).toBe('이렇게 이해했어요: 보관함 찾기 · 카페 (규칙)');
  });
});

describe('pet preferences', () => {
  it('falls back to defaults for missing or corrupt values', () => {
    expect(parsePetPreferences(null)).toEqual(DEFAULT_PET_PREFERENCES);
    expect(parsePetPreferences('{bad')).toEqual(DEFAULT_PET_PREFERENCES);
    expect(parsePetPreferences(JSON.stringify({ size: 'huge', position: { x: 2, y: 0.5 }, restUntil: 'tomorrow', hidden: true }))).toEqual({
      ...DEFAULT_PET_PREFERENCES,
      hidden: true,
    });
  });
  it('rests until the next KST date', () => {
    expect(petResting({ ...DEFAULT_PET_PREFERENCES, restUntil: '2026-11-21' }, '2026-11-20')).toBe(true);
    expect(petResting({ ...DEFAULT_PET_PREFERENCES, restUntil: '2026-11-21' }, '2026-11-21')).toBe(false);
  });
  it('loads once, keeps the session value when a write fails, and reports it', async () => {
    let fail = true;
    const writes: string[] = [];
    const store = createPetPreferencesStore({
      getItem: async () => JSON.stringify({ enabled: true, size: 'large' }),
      setItem: async (_key, value) => { writes.push(value); if (fail) throw new Error('disk'); },
    });
    expect(store.getSnapshot().loaded).toBe(false);
    await store.load();
    expect(store.getSnapshot().value.size).toBe('large');
    store.update({ hidden: true });
    await Promise.resolve();
    await Promise.resolve();
    expect(store.getSnapshot()).toMatchObject({ value: { hidden: true }, persistFailed: true });
    fail = false;
    store.update({ hidden: false });
    await Promise.resolve();
    await Promise.resolve();
    expect(store.getSnapshot()).toMatchObject({ value: { hidden: false }, persistFailed: false });
    expect(JSON.parse(writes[1]!)).toMatchObject({ hidden: false, size: 'large' });
  });
});
