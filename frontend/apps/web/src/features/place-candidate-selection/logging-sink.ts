import type { CommitPlaceSelections, PlaceSelectionCommitment } from '@pinpop/shared';

export interface RedactedPlaceSelectionSummary {
  readonly selectedCount: number;
}

export function redactPlaceSelectionCommitment(
  commitment: PlaceSelectionCommitment,
): RedactedPlaceSelectionSummary {
  return {
    selectedCount: commitment.selections.length,
  };
}

export const developmentPlaceSelectionLoggingSink: CommitPlaceSelections = (commitment) => {
  if (process.env.NODE_ENV === 'production') {
    return;
  }
  console.info('[PinPop place selections]', redactPlaceSelectionCommitment(commitment));
};
