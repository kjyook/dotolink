import { assertSavedPlaceCardTimestamp } from "./attempt";
import type {
  SavedPlaceCardClientState,
  SavedPlaceCardPublicState,
} from "./types";

export function projectSavedPlaceCardState(
  state: SavedPlaceCardClientState,
  nowEpochMs: number,
): SavedPlaceCardPublicState {
  assertSavedPlaceCardTimestamp(nowEpochMs, "nowEpochMs");
  if (state.phase === "succeeded") {
    return Object.freeze({
      phase: state.phase,
      busy: false,
      canRetry: false,
      summary: state.summary,
      failure: null,
    });
  }
  if (state.phase === "retryable-failed" || state.phase === "terminal-failed") {
    const failure = Object.freeze({
      reason: state.failure.reason,
      retryable: state.failure.retryable,
      savedPlaceProblemCode: state.failure.savedPlaceProblemCode,
      authAction: state.failure.authAction,
      retryNotBeforeEpochMs: state.failure.retryNotBeforeEpochMs,
      requiredAuthStep: state.failure.requiredAuthStep,
    });
    return Object.freeze({
      phase: state.phase,
      busy: false,
      canRetry:
        state.phase === "retryable-failed" &&
        failure.requiredAuthStep === null &&
        (failure.retryNotBeforeEpochMs === null ||
          nowEpochMs >= failure.retryNotBeforeEpochMs),
      summary: null,
      failure,
    });
  }
  return Object.freeze({
    phase: state.phase,
    busy: state.phase === "saving",
    canRetry: false,
    summary: null,
    failure: null,
  });
}
