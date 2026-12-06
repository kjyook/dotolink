import { SAVED_PLACE_CARD_DETAIL_COPY } from "./copy";
import type {
  SavedPlaceCardDetailEffect,
  SavedPlaceCardDetailExternalAction,
  SavedPlaceCardDetailPlaceholderControlId,
  SavedPlaceCardDetailRootIntent,
} from "./types";

export function activateSavedPlaceCardDetailPlaceholder(
  _controlId: SavedPlaceCardDetailPlaceholderControlId,
): SavedPlaceCardDetailEffect {
  return Object.freeze({
    type: "SHOW_LOCAL_NOTICE",
    message: SAVED_PLACE_CARD_DETAIL_COPY.placeholder.message,
    durationMs: SAVED_PLACE_CARD_DETAIL_COPY.placeholder.durationMs,
  });
}

export function activateSavedPlaceCardDetailExternalAction(
  action: SavedPlaceCardDetailExternalAction,
  openerAttemptGeneration: number,
): SavedPlaceCardDetailEffect {
  if (action.target === "REPRESENTATIVE_SOURCE" && action.originalUnavailable === true) {
    return Object.freeze({ type: "SHOW_LOCAL_NOTICE", message: "직접 저장한 카드라 원본이 없어요.", durationMs: 2000 });
  }
  if (
    !Number.isSafeInteger(openerAttemptGeneration) ||
    openerAttemptGeneration <= 0
  ) {
    throw new RangeError(
      "openerAttemptGeneration must be a positive safe integer",
    );
  }
  return Object.freeze({
    type: "OPEN_VERIFIED_EXTERNAL_URL",
    target: action.target,
    url: action.url,
    openerAttemptGeneration,
  });
}

export const createSavedPlaceCardDetailBackIntent =
  (): SavedPlaceCardDetailRootIntent => Object.freeze({ type: "BACK_TO_ARCHIVE" });

export const createSavedPlaceCardDetailOpenerFailureEffect =
  (): SavedPlaceCardDetailEffect =>
    Object.freeze({
      type: "SHOW_LOCAL_NOTICE",
      message: SAVED_PLACE_CARD_DETAIL_COPY.openerFailure.message,
      durationMs: SAVED_PLACE_CARD_DETAIL_COPY.openerFailure.durationMs,
    });
