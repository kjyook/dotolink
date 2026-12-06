import { expect, it, vi } from 'vitest';
vi.mock('../auth', async () => ({ ...await import('../auth/course-schedule-request/contract'), ...await import('../auth/recommendation-request/contract'), ...await import('../auth/recommendation-preference-request/contract') }));
import { decodeKeywordPreference, keywordPreferenceDraft, preferenceKeywords, preferenceKeywordGroups, type PreferenceKeywordId } from './preference-keywords';
import { nativeCourseFixture, tick } from './course-test-fixtures';

// Independent historical storage fixture: never derive old expected text from the current catalog.
const originalWords = [
  ['quiet', '조용한 공간'], ['cozy', '아늑한 공간'], ['vintage', '빈티지 분위기'], ['sunny', '햇살 가득한 공간'],
  ['hand_drip', '핸드드립 커피'], ['latte', '라떼'], ['dessert', '디저트'], ['ice_cream', '아이스크림'],
  ['solo', '혼자 쉬기 좋은 곳'], ['conversation', '대화하기 좋은 곳'], ['photogenic', '사진 찍기 좋은 곳'], ['plants', '식물이 있는 공간'],
  ['korean_food', '한식'], ['japanese_food', '일식'], ['western_food', '양식'], ['chinese_food', '중식'],
] as const;
it('round-trips every 3–5 selection of the frozen 16 words without changing the v1 text wire', () => {
  const ids = originalWords.map(word => word[0]); let count = 0;
  expect(preferenceKeywords.slice(0, 16).map(word => [word.id, word.phrase])).toEqual(originalWords);
  for (let mask = 0; mask < 1 << ids.length; mask++) {
    const chosen = ids.filter((_, i) => mask & (1 << i)); if (chosen.length < 3 || chosen.length > 5) continue;
    const text = keywordPreferenceDraft([...chosen].reverse());
    expect(text).toBe('선호하는 취향: ' + originalWords.filter(word => chosen.includes(word[0])).map(word => word[1]).join(', ') + '.');
    expect(decodeKeywordPreference(text)).toEqual(chosen);
    expect([...text].length).toBeLessThanOrEqual(500); expect(new TextEncoder().encode(JSON.stringify({ preferenceText: text })).byteLength).toBeLessThan(8192); count++;
  }
  expect(count).toBe(6748);
});
it.each(['', '조용한 카페를 좋아해요.', '선호하는 취향: 조용한 공간, 라떼.', '선호하는 취향: 조용한 공간, 라떼, 라떼.', '선호하는 취향: 라떼, 조용한 공간, 아늑한 공간.', '선호하는 취향: 조용한 공간, 아늑한 공간, 알 수 없는 말.', '선호하는 취향: 조용한 공간, 아늑한 공간, 라떼. ', '선호하는 취향: 조용한 공간,아늑한 공간,라떼.'])('keeps non-canonical legacy text verbatim: %s', text => expect(decodeKeywordPreference(text)).toBeNull());
it('keeps legacy until explicit replacement, limits selection and does no PUT on cancellation', async () => {
  const f = nativeCourseFixture(), original = f.store.preferenceText;
  f.controller.openRecommendation(); await tick(); f.controller.editPreference();
  expect(f.controller.getSnapshot().preference.keywordIds).toBeNull();
  f.controller.togglePreferenceKeyword('quiet'); await f.controller.savePreference();
  expect(f.store.preferenceText).toBe(original);
  f.controller.replacePreferenceWithKeywords();
  for (const id of ['quiet', 'cozy', 'latte', 'dessert', 'plants', 'solo'] as const) f.controller.togglePreferenceKeyword(id);
  expect(f.controller.getSnapshot().preference.keywordIds).toHaveLength(5);
  f.controller.discardAndReturn(); expect(f.store.preferenceText).toBe(original); expect(f.controller.getSnapshot().preference.keywordIds).toBeNull();
  f.controller.dispose();
});

it('covers all 40 unique choices and new words in mixed 3/4/5 selections independent of screen order', () => {
  expect(preferenceKeywords).toHaveLength(40);
  expect(new Set(preferenceKeywords.map(word => word.id)).size).toBe(40);
  expect(new Set(preferenceKeywords.map(word => word.phrase)).size).toBe(40);
  const displayIds = preferenceKeywordGroups.flatMap(group => [...group.primary, ...group.additional]);
  expect(displayIds).toHaveLength(40); expect(new Set(displayIds)).toEqual(new Set(preferenceKeywords.map(word => word.id)));
  for (const word of preferenceKeywords.slice(16)) for (const size of [3, 4, 5]) {
    const selected: PreferenceKeywordId[] = ['quiet', 'japanese_food', word.id];
    for (const other of preferenceKeywords.slice(16).reverse()) {
      if (selected.length === size) break;
      if (!selected.includes(other.id)) selected.push(other.id);
    }
    const text = keywordPreferenceDraft(selected), decoded = decodeKeywordPreference(text)!;
    expect(decoded).toHaveLength(size); expect(new Set(decoded)).toEqual(new Set(selected));
    expect(keywordPreferenceDraft([...selected].reverse())).toBe(text);
    expect(text).toContain(word.phrase); expect([...text].length).toBeLessThanOrEqual(500);
    expect(new TextEncoder().encode(JSON.stringify({ preferenceText: text })).byteLength).toBeLessThan(8192);
  }
  expect(keywordPreferenceDraft(['coffee', 'music', 'japanese_food'])).toBe('선호하는 취향: 일식, 음악을 즐기기 좋은 곳, 커피.');
  expect(decodeKeywordPreference(keywordPreferenceDraft(['quiet','cozy','modern','retro','coffee','tea']))).toBeNull();
});
