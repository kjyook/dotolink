import {
  createInitialCandidateChoices,
  deriveCandidateChoiceCounts,
  toggleCandidateChoice,
  type PlaceResolutionRowViewModel,
  type PlaceSelectionCounts,
  type PlaceSelectionState,
} from '@pinpop/shared';

export function createPlaceCandidateSelectionState(
  rows: readonly PlaceResolutionRowViewModel[],
): PlaceSelectionState {
  return createInitialCandidateChoices(rows);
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
