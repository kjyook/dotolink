/** Canonical storage phrases/order are immutable. New words append; display order is separate. */
export const preferenceKeywords = [
  { id: 'quiet', label: '조용한', phrase: '조용한 공간', group: '분위기와 공간' },
  { id: 'cozy', label: '아늑한', phrase: '아늑한 공간', group: '분위기와 공간' },
  { id: 'vintage', label: '빈티지', phrase: '빈티지 분위기', group: '분위기와 공간' },
  { id: 'sunny', label: '햇살 가득', phrase: '햇살 가득한 공간', group: '분위기와 공간' },
  { id: 'hand_drip', label: '핸드드립', phrase: '핸드드립 커피', group: '카페 취향' },
  { id: 'latte', label: '라떼', phrase: '라떼', group: '카페 취향' },
  { id: 'dessert', label: '디저트', phrase: '디저트', group: '카페 취향' },
  { id: 'ice_cream', label: '아이스크림', phrase: '아이스크림', group: '카페 취향' },
  { id: 'solo', label: '혼자 쉬기', phrase: '혼자 쉬기 좋은 곳', group: '시간을 보내는 방식' },
  { id: 'conversation', label: '대화하기', phrase: '대화하기 좋은 곳', group: '시간을 보내는 방식' },
  { id: 'photogenic', label: '사진 찍기', phrase: '사진 찍기 좋은 곳', group: '시간을 보내는 방식' },
  { id: 'plants', label: '식물이 있는', phrase: '식물이 있는 공간', group: '분위기와 공간' },
  { id: 'korean_food', label: '한식', phrase: '한식', group: '음식 취향' },
  { id: 'japanese_food', label: '일식', phrase: '일식', group: '음식 취향' },
  { id: 'western_food', label: '양식', phrase: '양식', group: '음식 취향' },
  { id: 'chinese_food', label: '중식', phrase: '중식', group: '음식 취향' },
  { id: 'modern', label: '모던한', phrase: '모던한 분위기', group: '분위기와 공간' },
  { id: 'retro', label: '레트로', phrase: '레트로 분위기', group: '분위기와 공간' },
  { id: 'stylish', label: '감각적인', phrase: '감각적인 분위기', group: '분위기와 공간' },
  { id: 'minimal', label: '미니멀한', phrase: '미니멀한 공간', group: '분위기와 공간' },
  { id: 'warm', label: '따뜻한', phrase: '따뜻한 분위기', group: '분위기와 공간' },
  { id: 'lively', label: '활기찬', phrase: '활기찬 분위기', group: '분위기와 공간' },
  { id: 'music', label: '음악이 있는', phrase: '음악을 즐기기 좋은 곳', group: '분위기와 공간' },
  { id: 'scenic', label: '경치 좋은', phrase: '경치를 즐기기 좋은 곳', group: '분위기와 공간' },
  { id: 'lingering', label: '여유롭게 머물기', phrase: '여유롭게 머물기 좋은 곳', group: '시간을 보내는 방식' },
  { id: 'date', label: '데이트', phrase: '데이트하기 좋은 곳', group: '시간을 보내는 방식' },
  { id: 'friends', label: '친구와 만나기', phrase: '친구와 만나기 좋은 곳', group: '시간을 보내는 방식' },
  { id: 'reading', label: '책 읽기', phrase: '책 읽기 좋은 곳', group: '시간을 보내는 방식' },
  { id: 'work_study', label: '작업·공부', phrase: '작업하거나 공부하기 좋은 곳', group: '시간을 보내는 방식' },
  { id: 'coffee', label: '커피', phrase: '커피', group: '카페 취향' },
  { id: 'tea', label: '차', phrase: '차', group: '카페 취향' },
  { id: 'bakery', label: '베이커리', phrase: '베이커리', group: '카페 취향' },
  { id: 'brunch', label: '브런치', phrase: '브런치', group: '카페 취향' },
  { id: 'fruit_drinks', label: '과일 음료', phrase: '과일 음료', group: '카페 취향' },
  { id: 'spicy', label: '매콤한', phrase: '매콤한 음식', group: '음식 취향' },
  { id: 'mild', label: '담백한', phrase: '담백한 음식', group: '음식 취향' },
  { id: 'hearty', label: '든든한 식사', phrase: '든든한 식사', group: '음식 취향' },
  { id: 'light_meal', label: '가벼운 식사', phrase: '가벼운 식사', group: '음식 취향' },
  { id: 'noodles', label: '면 요리', phrase: '면 요리', group: '음식 취향' },
  { id: 'grilled', label: '구이 요리', phrase: '구이 요리', group: '음식 취향' },
] as const;
export type PreferenceKeywordId = (typeof preferenceKeywords)[number]['id'];

/** Screen sections may evolve without changing stored sentence order. */
export const preferenceKeywordGroups = [
  { id: 'atmosphere', label: '분위기와 공간', primary: ['quiet', 'cozy', 'vintage', 'modern', 'retro', 'music'], additional: ['stylish', 'minimal', 'warm', 'lively', 'sunny', 'plants', 'scenic'] },
  { id: 'time', label: '시간을 보내는 방식', primary: ['solo', 'conversation', 'photogenic', 'lingering', 'date', 'friends'], additional: ['reading', 'work_study'] },
  { id: 'cafe', label: '카페 취향', primary: ['coffee', 'dessert', 'tea', 'bakery', 'brunch'], additional: ['fruit_drinks', 'hand_drip', 'latte', 'ice_cream'] },
  { id: 'food', label: '음식 취향', primary: ['korean_food', 'japanese_food', 'western_food', 'chinese_food', 'spicy', 'mild'], additional: ['hearty', 'light_meal', 'noodles', 'grilled'] },
] as const satisfies readonly { id: string; label: string; primary: readonly PreferenceKeywordId[]; additional: readonly PreferenceKeywordId[] }[];
const prefix = '선호하는 취향: ';

/** Also represents incomplete memory drafts; only 3–5 may cross the save boundary. */
export function keywordPreferenceDraft(ids: readonly PreferenceKeywordId[]): string {
  const phrases = preferenceKeywords.filter(word => ids.includes(word.id)).map(word => word.phrase);
  return phrases.length === 0 ? '' : prefix + phrases.join(', ') + '.';
}
export function decodeKeywordPreference(text: string): readonly PreferenceKeywordId[] | null {
  if (!text.startsWith(prefix) || !text.endsWith('.')) return null;
  const phrases = text.slice(prefix.length, -1).split(', ');
  if (phrases.length < 3 || phrases.length > 5 || new Set(phrases).size !== phrases.length) return null;
  const words = phrases.map(phrase => preferenceKeywords.find(word => word.phrase === phrase));
  if (words.some(word => !word)) return null;
  const ids = words.map(word => word!.id);
  return keywordPreferenceDraft(ids) === text ? ids : null;
}
export function preferenceDisplayText(text: string): string {
  const ids = decodeKeywordPreference(text);
  return ids ? preferenceKeywords.filter(word => ids.includes(word.id)).map(word => word.label).join(' · ') : text;
}
