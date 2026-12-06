import {
  formatSavedPlaceCardDetailConfirmationIndicator,
  type SavedPlaceCardDetailGridCell,
} from '@pinpop/shared/saved-place-card-detail-client';

export function DetailConfirmationProgress({ cell }: { readonly cell: SavedPlaceCardDetailGridCell }) {
  const progress = cell.confirmationProgress;
  if (progress === null) return cell.value;
  const { label, dots } = formatSavedPlaceCardDetailConfirmationIndicator(progress);
  return (
    <span data-testid="saved-place-detail-confirmation" aria-live="off" className="inline-flex min-w-[7ch]">
      {label}
      {dots ? <span aria-hidden="true" className="inline-block w-[3ch]">{dots}</span> : null}
    </span>
  );
}
