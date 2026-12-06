import type { NativeRecommendationField, NativeRecommendationInput, NativeRecommendationValue } from '../auth';

export type CourseRecommendation = Readonly<{
  input: NativeRecommendationInput;
  filtersExpanded: boolean;
  phase: 'input' | 'loading' | 'ready' | 'empty' | 'error' | 'unavailable' | 'limited' | 'auth';
  value: NativeRecommendationValue | null;
  submitted: NativeRecommendationInput | null;
  invalid: NativeRecommendationField | null;
  validationAttempt: number;
  generation: number;
  ownerEpoch: number | null;
  retryAt: number | null;
}>;

export const emptyCourseRecommendation = (): CourseRecommendation => ({
  input: { scope: 'MY_PLACES', query: '', region: '', category: 'CAFE' },
  filtersExpanded: false,
  phase: 'input', value: null, submitted: null, invalid: null, validationAttempt: 0,
  generation: 0, ownerEpoch: null, retryAt: null,
});

/** Only exact, distinct owner card IDs may cross into the existing course editor. */
export function recommendationCanCreateCourse(value: NativeRecommendationValue | null): boolean {
  if (value?.status !== 'READY' || value.items.length < 1 || value.items.length > 3) return false;
  const ids = value.items.map(item => item.cardId);
  return ids.every(id => id !== null && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(id)) && new Set(ids).size === ids.length;
}

export const recommendationError = (field: NativeRecommendationField): string => field === 'query'
  ? '오늘 원하는 점을 500자 이내로 적어주세요.' : field === 'region'
    ? '지역은 80자 이내로 적어주세요.' : '입력한 내용을 확인해주세요. 사용할 수 없는 문자나 너무 긴 내용이 있어요.';
