import type { PreferenceKeywordId } from './preference-keywords';
export type CoursePreference = Readonly<{
  phase: 'idle' | 'loading' | 'input' | 'saving' | 'error' | 'load-error' | 'unknown' | 'checking' | 'conflict';
  saved: string | null; draft: string; submitted: string | null; editing: boolean;
  ownerEpoch: number | null; message: string | null; authRequired: boolean;
  returnView: 'recommendation' | 'places';
  keywordIds: readonly PreferenceKeywordId[] | null;
}>;
export const emptyCoursePreference = (): CoursePreference => ({ phase: 'idle', saved: null, draft: '', submitted: null,
  editing: false, ownerEpoch: null, message: null, authRequired: false, returnView: 'recommendation', keywordIds: [] });
export const preferenceBackBlocked = (p: CoursePreference): boolean => ['saving', 'unknown', 'checking'].includes(p.phase);
