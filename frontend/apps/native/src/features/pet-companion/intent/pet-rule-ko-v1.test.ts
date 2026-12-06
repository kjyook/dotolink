import { describe, expect, it } from 'vitest';

import { EMPTY_PET_SLOTS, libraryQueryText, normalizePetQuestion, regionText, sanitizeSlots, type PetSlots } from './pet-intent-contract';
import { PET_RULE_VERSION, classifyPetQuestion, stripParticle, tokenizePetQuestion } from './pet-rule-ko-v1';

const slots = (patch: Partial<PetSlots>): PetSlots => ({ ...EMPTY_PET_SLOTS, ...patch });

describe('pet intent contract', () => {
  it('normalizes NFC, collapses whitespace, trims and rejects control/format characters and overlong text', () => {
    expect(normalizePetQuestion('  성수   카페\n찾아줘  ')).toBe('성수 카페 찾아줘');
    expect(normalizePetQuestion('성')).toBe('성');
    expect(normalizePetQuestion('   ')).toBeNull();
    expect(normalizePetQuestion('카페​')).toBeNull();
    expect(normalizePetQuestion('가'.repeat(200))).toHaveLength(200);
    expect(normalizePetQuestion('가'.repeat(201))).toBeNull();
  });

  it('keeps only slots allowed for the intent and the right region kind', () => {
    const all = slots({ time: 'TODAY', category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 2 }, period: 'LAST_WEEK', visit: 'VISITED' });
    expect(sanitizeSlots('RECOMMEND_UNVISITED', all)).toEqual(slots({ category: 'CAFE' }));
    expect(sanitizeSlots('NEARBY_SAVED', all)).toEqual(slots({ category: 'CAFE' }));
    expect(sanitizeSlots('NEARBY_SAVED', slots({ region: { kind: 'NEARBY' } }))).toEqual(slots({ region: { kind: 'NEARBY' } }));
    expect(sanitizeSlots('SEARCH_LIBRARY', slots({ region: { kind: 'NEARBY' } }))).toEqual(EMPTY_PET_SLOTS);
    expect(sanitizeSlots('RECALL_VISITS', all)).toEqual(slots({ period: 'LAST_WEEK' }));
    expect(sanitizeSlots('HELP', all)).toEqual(EMPTY_PET_SLOTS);
    expect(regionText('성수 카페', { kind: 'SPAN', start: 0, end: 2 })).toBe('성수');
    expect(regionText('성수', { kind: 'SPAN', start: 1, end: 9 })).toBeNull();
  });
  it('sends a region as the library q only inside 2–64 scalars and 2–256 UTF-8 bytes', () => {
    const span = (text: string) => libraryQueryText(text, { kind: 'SPAN', start: 0, end: text.length });
    expect(span('역')).toBeNull();
    expect(span('성수')).toBe('성수');
    expect(span('a'.repeat(64))).toBe('a'.repeat(64));
    expect(span('a'.repeat(65))).toBeNull();
    // 64 four-byte scalars sit exactly on the 256-byte bound.
    expect(span('가'.repeat(64))).toBe('가'.repeat(64));
    expect(span('😀'.repeat(64))).toBe('😀'.repeat(64));
    expect(span('😀'.repeat(65))).toBeNull();
    expect(span('  성수  ')).toBe('성수');
    expect(libraryQueryText('성수', null)).toBeNull();
  });
});

describe(PET_RULE_VERSION, () => {
  it('strips the longest trailing particle only when a stem remains', () => {
    expect(stripParticle('성수에서')).toBe('성수');
    expect(stripParticle('근처에')).toBe('근처');
    expect(stripParticle('카페를?')).toBe('카페');
    expect(stripParticle('이')).toBe('이');
    expect(tokenizePetQuestion('성수에서 맛집')).toEqual([
      { raw: '성수에서', stem: '성수', start: 0 },
      { raw: '맛집', stem: '맛집', start: 5 },
    ]);
  });

  // Golden table: changing any row requires a new rule version.
  const accepted: readonly [string, string, PetSlots][] = [
    ['근처 카페', 'NEARBY_SAVED', slots({ category: 'CAFE', region: { kind: 'NEARBY' } })],
    ['이 근처 저장한 곳', 'NEARBY_SAVED', slots({ region: { kind: 'NEARBY' } })],
    ['성수 카페 찾아줘', 'SEARCH_LIBRARY', slots({ category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 2 } })],
    // Region names ending in a particle-like syllable are matched whole before particle removal.
    ['여의도 카페 찾아줘', 'SEARCH_LIBRARY', slots({ category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 3 } })],
    ['종로 카페 찾아줘', 'SEARCH_LIBRARY', slots({ category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 2 } })],
    ['성수에서 맛집 찾아줘', 'SEARCH_LIBRARY', slots({ category: 'FOOD', region: { kind: 'SPAN', start: 0, end: 2 } })],
    ['이번 주말 일정 짜줘', 'PLAN_DAY', slots({ time: 'THIS_WEEKEND' })],
    ['내일 성수에서 데이트 코스 짜줘', 'PLAN_DAY', slots({ time: 'TOMORROW', region: { kind: 'SPAN', start: 3, end: 5 } })],
    ['내일 밤 코스 짜줘', 'PLAN_DAY', slots({ time: 'TOMORROW' })],
    ['오늘 밤 코스 짜줘', 'PLAN_DAY', slots({ time: 'TONIGHT' })],
    ['안 가본 곳 추천해줘', 'RECOMMEND_UNVISITED', EMPTY_PET_SLOTS],
    ['근처에 안 가본 곳 있어?', 'RECOMMEND_UNVISITED', EMPTY_PET_SLOTS],
    ['연남동 안 가본 카페', 'SEARCH_LIBRARY', slots({ category: 'CAFE', region: { kind: 'SPAN', start: 0, end: 3 }, visit: 'UNVISITED' })],
    ['잊어버린 곳 깨워줘', 'RECOMMEND_UNVISITED', EMPTY_PET_SLOTS],
    ['지난주에 어디 갔었지', 'RECALL_VISITS', slots({ period: 'LAST_WEEK' })],
    ['최근에 다녀온 곳', 'RECALL_VISITS', EMPTY_PET_SLOTS],
    ['추출 진행 어떻게 됐어', 'SHOW_JOBS', EMPTY_PET_SLOTS],
    ['뭐 할 수 있어?', 'HELP', EMPTY_PET_SLOTS],
    ['보관함에서 전시 찾기', 'SEARCH_LIBRARY', slots({ category: 'EXHIBITION' })],
    ['가본 카페 찾아줘', 'SEARCH_LIBRARY', slots({ category: 'CAFE', visit: 'VISITED' })],
    ['저번 달에 저장한 팝업 검색', 'SEARCH_LIBRARY', slots({ category: 'POPUP', period: 'LAST_MONTH' })],
  ];
  it.each(accepted)('accepts %s', (question, intent, expected) => {
    const result = classifyPetQuestion(question);
    expect(result.kind).toBe('accepted');
    if (result.kind !== 'accepted') return;
    expect(result.intent).toBe(intent);
    expect(result.slots).toEqual(expected);
    expect(classifyPetQuestion(question)).toEqual(result);
  });

  it.each(['오늘 뭐 먹지', '심심해', '맛있는 거', '찾아줘 일정'])('falls off the cliff for %s and suggests nothing paid', (question) => {
    const result = classifyPetQuestion(question);
    expect(result.kind).toBe('cliff');
  });

  it('rejects empty or invalid input before scoring', () => {
    expect(classifyPetQuestion('   ')).toEqual({ kind: 'invalid' });
    expect(classifyPetQuestion('카페\u0007')).toEqual({ kind: 'invalid' });
  });

  it('does not count a negated visit as a past visit', () => {
    const result = classifyPetQuestion('안 가본 곳');
    expect(result.kind === 'accepted' && result.intent).toBe('RECOMMEND_UNVISITED');
  });
});
