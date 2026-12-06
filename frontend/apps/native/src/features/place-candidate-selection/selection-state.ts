import type { ClientPlaceRow as PlaceResolutionRowViewModel } from '@pinpop/shared';
import { createInitialCandidateChoices, deriveCandidateChoiceCounts, toggleCandidateChoice, type PlaceSelectionCounts, type PlaceSelectionState } from '@pinpop/shared';

export function createPlaceCandidateSelectionState(
  rows: readonly PlaceResolutionRowViewModel[],
  sourcePlaces: readonly Readonly<{
    placeContextId: string;
    identityKind?: string;
    recovery?: Readonly<{reason: string}>;
  }>[] = [],
): PlaceSelectionState {
  // Projection intentionally omits source-level recovery/identity. Keep that
  // independent confirmation authority when choosing a Native-only default.
  const eligible = new Set(sourcePlaces.filter(place =>
    place.identityKind === 'NAMED' && place.recovery !== undefined &&
    place.recovery.reason !== 'NEEDS_USER_INPUT').map(place => place.placeContextId));
  const choices = { ...createInitialCandidateChoices(rows) };
  for (const row of rows) {
    const candidate = row.candidates[0];
    const confirmation = isConfirmationCandidateRow(row) && sourcePlaces.some(place =>
      place.placeContextId === row.placeContextId && place.identityKind === 'NAMED' && place.recovery?.reason === 'NEEDS_USER_INPUT');
    if ((!eligible.has(row.placeContextId) && !confirmation) || row.state !== 'NEEDS_CHOICE' || row.candidates.length !== 1 ||
        !candidate || !('neutral' in candidate)) continue;
    const value = candidate.neutral;
    if (value.regionMatch === 'UNVERIFIABLE' &&
        value.identitySelection !== 'CHOOSE_EXISTING_OR_NEW' &&
        !Object.values(value.floorUnitMatch).some(match =>
          match === 'UNVERIFIABLE' || match === 'CONFLICTED')) {
      choices[row.placeContextId] = candidate.candidateId;
    }
  }
  return choices;
}

export function togglePlaceCandidateSelection(
  rows: readonly PlaceResolutionRowViewModel[],
  selections: PlaceSelectionState,
  placeContextId: string,
  candidateId: string,
): PlaceSelectionState {
  return toggleCandidateChoice(rows, selections, placeContextId, candidateId);
}

export function derivePlaceCandidateSelectionCounts(
  rows: readonly PlaceResolutionRowViewModel[],
  selections: PlaceSelectionState,
): PlaceSelectionCounts {
  return deriveCandidateChoiceCounts(rows, selections);
}

export type { PlaceSelectionCounts, PlaceSelectionState };

/** A server-reserved fallback is selectable, but never represented as a verified match. */
export function isConfirmationCandidateRow(row: import('@pinpop/shared').ClientPlaceRow): boolean {
  const candidate = row.candidates[0];
  return row.candidates.length === 1 && candidate !== undefined && 'neutral' in candidate &&
    candidate.candidateId === `${row.placeContextId}:naver:confirmation:1` &&
    candidate.neutral.regionMatch === 'UNVERIFIABLE' &&
    candidate.neutral.identitySelection !== 'CHOOSE_EXISTING_OR_NEW' &&
    !Object.values(candidate.neutral.floorUnitMatch).some(match => match === 'UNVERIFIABLE' || match === 'CONFLICTED');
}
