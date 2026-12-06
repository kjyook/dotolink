import type { CommitPlaceSelections, PlaceSelectionCommitment } from '@pinpop/shared';

export interface RedactedPlaceSelectionSummary {
  readonly requestId: string;
  readonly selectedCount: number;
  readonly selections: readonly {
    readonly candidateId: string;
    readonly placeContextId: string;
  }[];
}

export function redactPlaceSelectionCommitment(
  commitment: PlaceSelectionCommitment,
): RedactedPlaceSelectionSummary {
  return {
    requestId: commitment.requestId,
    selectedCount: commitment.selections.length,
    selections: commitment.selections.map((selection) => ({
      placeContextId: selection.placeContextId,
      candidateId: selection.candidateId,
    })),
  };
}

export const developmentPlaceSelectionLoggingSink: CommitPlaceSelections = (commitment) => {
  if (typeof __DEV__ === 'undefined' || !__DEV__) {
    return;
  }
  console.info('[PinPop place selections]', redactPlaceSelectionCommitment(commitment));
};
