import { SAVED_PLACE_CARD_DETAIL_COPY } from "./copy";
import { SAVED_PLACE_CARD_DETAIL_POLL_CEILING_MS } from "./policy";
import type {
  SavedPlaceCardDetailBodyPresentation,
  SavedPlaceCardDetailConfirmationProgress,
  SavedPlaceCardDetailInfoGrid,
} from "./types";

export function savedPlaceCardDetailConfirmationSeconds(
  t0EpochMs: number,
  nowEpochMs: number,
  previousSeconds: number,
): number {
  if (!Number.isSafeInteger(nowEpochMs) || nowEpochMs < 0) return previousSeconds;
  const elapsedMs = Math.max(0, Math.min(
    SAVED_PLACE_CARD_DETAIL_POLL_CEILING_MS,
    nowEpochMs - t0EpochMs,
  ));
  return Math.max(previousSeconds, Math.floor(elapsedMs / 1_000));
}

export function createSavedPlaceCardDetailConfirmationProgress(
  kind: SavedPlaceCardDetailConfirmationProgress["kind"],
  elapsedSeconds: number,
): SavedPlaceCardDetailConfirmationProgress {
  if (!Number.isInteger(elapsedSeconds) || elapsedSeconds < 0 || elapsedSeconds > 12) {
    throw new RangeError("confirmation elapsed seconds must be an integer from 0 to 12");
  }
  return Object.freeze({
    kind,
    elapsedSeconds,
    label: `${elapsedSeconds}초${kind === "STOPPED" ? " 경과" : ""}`,
  });
}

export function formatSavedPlaceCardDetailConfirmationIndicator(
  progress: SavedPlaceCardDetailConfirmationProgress,
): { readonly label: string; readonly dots: string } {
  return {
    label: progress.kind === "RUNNING" ? "확인중" : SAVED_PLACE_CARD_DETAIL_COPY.confirmationDelayedValue,
    dots: progress.kind === "RUNNING" ? ".".repeat(progress.elapsedSeconds % 3 + 1) : "",
  };
}

export function projectSavedPlaceCardDetailConfirmationProgress(
  body: SavedPlaceCardDetailBodyPresentation,
  elapsedSeconds: number,
  kind: SavedPlaceCardDetailConfirmationProgress["kind"] = "RUNNING",
): SavedPlaceCardDetailBodyPresentation {
  let changed = false;
  const infoGrid = body.infoGrid.map((cell) => {
    const progress = cell.confirmationProgress;
    if (progress === null ||
      progress.kind === kind && progress.elapsedSeconds === elapsedSeconds) return cell;
    changed = true;
    return Object.freeze({
      ...cell,
      confirmationProgress: createSavedPlaceCardDetailConfirmationProgress(kind, elapsedSeconds),
      ...(kind === "STOPPED" ? {
        value: SAVED_PLACE_CARD_DETAIL_COPY.confirmationDelayedValue,
      } : {}),
    });
  }) as unknown as SavedPlaceCardDetailInfoGrid;
  // Keep the hours/disclosure/notice references stable on a numeric-only update.
  return changed ? Object.freeze({ ...body, infoGrid: Object.freeze(infoGrid) }) : body;
}
