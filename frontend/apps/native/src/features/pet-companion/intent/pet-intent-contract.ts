/**
 * Pet intent contract (squirrel-pet-companion R8). This module is the only contract entry point other pet files
 * import. `squirrel-pet-ai-questions` R2 moved ownership of the intent/slot enums, the compatibility table,
 * `sanitizeSlots` and `normalizePetQuestion` to `@pinpop/shared/pet-companion`; this module re-exports them and keeps
 * only the Native-side helpers that read a question span. Keep it free of UI and runtime dependencies.
 */
import type { PetDecisionIntent, PetRegion, PetSlots } from '@pinpop/shared/pet-companion';

export {
  EMPTY_PET_SLOTS,
  PET_CATEGORIES,
  PET_DECISION_INTENTS,
  PET_INTENTS,
  PET_PERIODS,
  PET_QUESTION_MAX_CODE_POINTS,
  PET_TIMES,
  PET_VISITS,
  normalizePetQuestion,
  sanitizeSlots,
  type PetCategory,
  type PetDecisionIntent,
  type PetIntent,
  type PetPeriod,
  type PetRegion,
  type PetSlots,
  type PetTime,
  type PetVisit,
} from '@pinpop/shared/pet-companion';

export type PetSlotName = keyof PetSlots;

/** A free rule or chip decides a {@link PetIntent}; only the paid step may add `RECOMMEND_NEW` (`pet-ai-recommend-handoff` R1). */
export type PetIntentDecision = Readonly<{ intent: PetDecisionIntent; slots: PetSlots }>;

export function regionText(question: string, region: PetRegion | null): string | null {
  if (region === null || region.kind !== 'SPAN') return null;
  if (region.start < 0 || region.end > question.length || region.start >= region.end) return null;
  return question.slice(region.start, region.end);
}

/** Day recommendation `region` bound (`day-itinerary` request: at most 80 characters). */
export const PET_RECOMMENDATION_REGION_MAX_CODE_POINTS = 80;

/**
 * Region sent to the existing recommendation input (`pet-ai-recommend-handoff` R5): the question's SPAN text only,
 * trimmed; null when there is no span or it does not fit the recommendation request.
 */
export function recommendationRegionText(question: string, region: PetRegion | null): string | null {
  const span = regionText(question, region);
  if (span === null) return null;
  const text = span.normalize('NFC').replace(/\s+/gu, ' ').trim();
  const length = [...text].length;
  return length >= 1 && length <= PET_RECOMMENDATION_REGION_MAX_CODE_POINTS ? text : null;
}

/** Saved-place library `q` bounds (`saved-place-library-v3-api-and-user-state`). */
export const PET_LIBRARY_Q_MIN_SCALARS = 2;
export const PET_LIBRARY_Q_MAX_SCALARS = 64;
export const PET_LIBRARY_Q_MIN_BYTES = 2;
export const PET_LIBRARY_Q_MAX_BYTES = 256;

/**
 * Region span sent as the library `q` (R10 SEARCH_LIBRARY): only when the normalized span fits the
 * library contract; otherwise null so the search runs without the region instead of failing.
 */
export function libraryQueryText(question: string, region: PetRegion | null): string | null {
  const span = regionText(question, region);
  if (span === null) return null;
  const q = span.normalize('NFC').replace(/\s+/gu, ' ').trim();
  const scalars = [...q].length;
  const bytes = new TextEncoder().encode(q).length;
  if (scalars < PET_LIBRARY_Q_MIN_SCALARS || scalars > PET_LIBRARY_Q_MAX_SCALARS) return null;
  if (bytes < PET_LIBRARY_Q_MIN_BYTES || bytes > PET_LIBRARY_Q_MAX_BYTES) return null;
  return q;
}
