import type { AuthClientAction, AuthNextStep } from "../auth";
import type { PlaceSelectionCommitment } from "../place-resolution";
import {
  SAVED_PLACE_CARD_PROBLEM_RETRYABLE,
  SAVED_PLACE_CARD_PROBLEM_STATUS,
  savedPlaceCardProblemTitle,
  SAVED_PLACE_CARD_PROBLEM_TYPE,
  parseSavedPlaceCardBatchResponse,
  type SavedPlaceCardBatchResponse,
  type SavedPlaceCardProblem,
  type SavedPlaceCardSaveRequest,
  freezeSavedPlaceCardSaveRequest,
  savedPlaceCardRequestCount,
} from "../saved-place-card";
import {
  assertSavedPlaceCardPrincipalEpoch,
  assertSavedPlaceCardTimestamp,
  buildSavedPlaceCardRequest,
  SavedPlaceCardClientContractViolation,
  type SavedPlaceResolutionResponse,
} from "./attempt";
import type {
  SavedPlaceCardAuthAction,
  SavedPlaceCardClientState,
  SavedPlaceCardCompletionFence,
  SavedPlaceCardDispatch,
  SavedPlaceCardFailure,
  SavedPlaceCardClientFailureReason,
  SavedPlaceCardFailureCompletion,
  SavedPlaceCardFrozenAttempt,
  SavedPlaceCardIdempotencyKeyFactory,
  SavedPlaceCardOutcomeSummary,
  SavedPlaceCardRequiredAuthStep,
  SavedPlaceCardSavingState,
  SavedPlaceCardTransition,
} from "./types";

const CONSERVATIVE_RATE_LIMIT_DELAY_MS = 60_000;

const freezeFailure = (
  reason: SavedPlaceCardClientFailureReason,
  retryable: boolean,
  options: {
    readonly savedPlaceProblemCode?: SavedPlaceCardProblem["code"] | null;
    readonly authAction?: SavedPlaceCardAuthAction | null;
    readonly retryNotBeforeEpochMs?: number | null;
    readonly requiredAuthStep?: SavedPlaceCardRequiredAuthStep | null;
  } = {},
): SavedPlaceCardFailure =>
  Object.freeze({
    reason,
    retryable,
    savedPlaceProblemCode: options.savedPlaceProblemCode ?? null,
    authAction: options.authAction ?? null,
    retryNotBeforeEpochMs: options.retryNotBeforeEpochMs ?? null,
    requiredAuthStep: options.requiredAuthStep ?? null,
  });

const idleAtGeneration = (generation: number): SavedPlaceCardClientState =>
  Object.freeze({ phase: "idle", generation });

export const createInitialSavedPlaceCardState = (): SavedPlaceCardClientState =>
  idleAtGeneration(0);

const nextGeneration = (state: SavedPlaceCardClientState): number => {
  const generation = state.generation + 1;
  if (!Number.isSafeInteger(generation)) {
    throw new SavedPlaceCardClientContractViolation(
      "Saved-place generation exceeded the safe integer range",
    );
  }
  return generation;
};

const dispatchFor = (
  attempt: SavedPlaceCardFrozenAttempt,
  dispatchSequence: number,
): SavedPlaceCardDispatch => {
  const fence: SavedPlaceCardCompletionFence = Object.freeze({
    generation: attempt.generation,
    dispatchSequence,
    principalEpoch: attempt.principalEpoch,
  });
  return Object.freeze({ fence, request: attempt.request });
};

export function startSavedPlaceCardSave(
  state: SavedPlaceCardClientState,
  input: {
    readonly response: SavedPlaceResolutionResponse;
    readonly commitment: PlaceSelectionCommitment;
    readonly createIdempotencyKey: SavedPlaceCardIdempotencyKeyFactory;
    readonly principalEpoch: number;
  },
): SavedPlaceCardTransition {
  if (state.phase !== "idle") {
    return Object.freeze({ state, dispatch: null });
  }

  assertSavedPlaceCardPrincipalEpoch(input.principalEpoch);
  const request = buildSavedPlaceCardRequest(
    input.response,
    input.commitment,
    input.createIdempotencyKey(),
  );
  return startSavedPlaceCardSaveRequest(state, {
    request,
    principalEpoch: input.principalEpoch,
  });
}

/** Starts from an already projected strict request, used by async minimal selection results. */
export function startSavedPlaceCardSaveRequest(
  state: SavedPlaceCardClientState,
  input: {
    readonly request: SavedPlaceCardSaveRequest;
    readonly principalEpoch: number;
  },
): SavedPlaceCardTransition {
  if (state.phase !== "idle") {
    return Object.freeze({ state, dispatch: null });
  }
  assertSavedPlaceCardPrincipalEpoch(input.principalEpoch);
  const request = freezeSavedPlaceCardSaveRequest(input.request);
  const generation = nextGeneration(state);
  const attempt: SavedPlaceCardFrozenAttempt = Object.freeze({
    generation,
    principalEpoch: input.principalEpoch,
    request,
  });
  const saving: SavedPlaceCardSavingState = Object.freeze({
    phase: "saving",
    generation,
    attempt,
    activeDispatchSequence: 1,
  });
  return Object.freeze({ state: saving, dispatch: dispatchFor(attempt, 1) });
}

const isSameFence = (
  state: SavedPlaceCardSavingState,
  fence: SavedPlaceCardCompletionFence,
): boolean =>
  state.generation === fence.generation &&
  state.activeDispatchSequence === fence.dispatchSequence &&
  state.attempt.principalEpoch === fence.principalEpoch;

const currentSavingState = (
  state: SavedPlaceCardClientState,
  currentPrincipalEpoch: number,
): SavedPlaceCardClientState => {
  assertSavedPlaceCardPrincipalEpoch(currentPrincipalEpoch);
  if (state.phase !== "saving") return state;
  if (state.attempt.principalEpoch !== currentPrincipalEpoch) {
    return idleAtGeneration(state.generation);
  }
  return state;
};

const fenceCanCommit = (
  state: SavedPlaceCardClientState,
  current: SavedPlaceCardClientState,
  fence: SavedPlaceCardCompletionFence,
): current is SavedPlaceCardSavingState =>
  current.phase === "saving" &&
  current === state &&
  isSameFence(current, fence);

const toFailureState = (
  state: SavedPlaceCardSavingState,
  failure: SavedPlaceCardFailure,
): SavedPlaceCardClientState => {
  if (failure.retryable) {
    return Object.freeze({
      phase: "retryable-failed",
      generation: state.generation,
      attempt: state.attempt,
      lastDispatchSequence: state.activeDispatchSequence,
      failure,
    });
  }
  return Object.freeze({
    phase: "terminal-failed",
    generation: state.generation,
    failure,
  });
};

const responseCompletenessFailure = (): SavedPlaceCardFailure =>
  freezeFailure("RESPONSE_INCOMPLETE", false);

const hasResponseCompletenessViolation = (
  value: unknown,
  expectedCount: number,
): boolean => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return false;
  }
  const items = (value as { readonly items?: unknown }).items;
  if (!Array.isArray(items)) return false;
  if (items.length !== expectedCount) return true;

  const seen = new Set<number>();
  for (const item of items) {
    const selectionIndex =
      typeof item === "object" && item !== null && !Array.isArray(item)
        ? (item as { readonly selectionIndex?: unknown }).selectionIndex
        : undefined;
    if (
      !Number.isInteger(selectionIndex) ||
      (selectionIndex as number) < 0 ||
      (selectionIndex as number) >= expectedCount ||
      seen.has(selectionIndex as number)
    ) {
      return true;
    }
    seen.add(selectionIndex as number);
  }
  return seen.size !== expectedCount;
};

const summarizeCompleteResponse = (
  response: SavedPlaceCardBatchResponse,
): SavedPlaceCardOutcomeSummary => {
  const outcomes = response.items.map((item) => item.outcome);

  return Object.freeze({
    total: outcomes.length,
    created: outcomes.filter((outcome) => outcome === "CREATED").length,
    sourceAttached: outcomes.filter((outcome) => outcome === "SOURCE_ATTACHED")
      .length,
    alreadySaved: outcomes.filter((outcome) => outcome === "ALREADY_SAVED")
      .length,
    outcomes: Object.freeze(outcomes),
  });
};

export function completeSavedPlaceCardSaveSuccess(
  state: SavedPlaceCardClientState,
  fence: SavedPlaceCardCompletionFence,
  currentPrincipalEpoch: number,
  responseBody: unknown,
): SavedPlaceCardClientState {
  const current = currentSavingState(state, currentPrincipalEpoch);
  if (!fenceCanCommit(state, current, fence)) return current;

  const expectedCount = savedPlaceCardRequestCount(current.attempt.request);
  if (hasResponseCompletenessViolation(responseBody, expectedCount)) {
    return toFailureState(current, responseCompletenessFailure());
  }
  let parsedResponse: SavedPlaceCardBatchResponse;
  try {
    parsedResponse = parseSavedPlaceCardBatchResponse(responseBody);
  } catch {
    return toFailureState(
      current,
      freezeFailure("OBSERVED_RESPONSE_INVALID", true),
    );
  }
  const summary = summarizeCompleteResponse(parsedResponse);
  return Object.freeze({
    phase: "succeeded",
    generation: current.generation,
    summary,
  });
}

const retryGateForObservedInvalidResponse = (
  status: number,
  nowEpochMs: number,
): number | null => {
  if (status !== 429) return null;
  assertSavedPlaceCardTimestamp(nowEpochMs, "nowEpochMs");
  const gate = nowEpochMs + CONSERVATIVE_RATE_LIMIT_DELAY_MS;
  assertSavedPlaceCardTimestamp(gate, "retryNotBeforeEpochMs");
  return gate;
};

const validateObservedStatus = (status: number): void => {
  if (!Number.isInteger(status) || status < 100 || status > 599) {
    throw new SavedPlaceCardClientContractViolation(
      "Observed response status must be an integer from 100 through 599",
    );
  }
};

const failureFromProblem = (
  problem: SavedPlaceCardProblem,
  retryNotBeforeEpochMs?: number | null,
): SavedPlaceCardFailure => {
  const retryable = SAVED_PLACE_CARD_PROBLEM_RETRYABLE[problem.code];
  if (
    retryable === undefined ||
    retryable !== problem.retryable ||
    problem.status !== SAVED_PLACE_CARD_PROBLEM_STATUS[problem.code] ||
    problem.type !== SAVED_PLACE_CARD_PROBLEM_TYPE ||
    problem.title !== savedPlaceCardProblemTitle(problem.code)
  ) {
    return freezeFailure("OBSERVED_RESPONSE_INVALID", false);
  }
  return freezeFailure("SAVED_PLACE_PROBLEM", retryable, {
    savedPlaceProblemCode: problem.code,
    retryNotBeforeEpochMs: problem.code === "SAVED_PLACE_CARD_RATE_LIMITED" ? validateOptionalRetryGate(retryNotBeforeEpochMs) : null,
  });
};

const requiredAuthStep = (
  action: AuthClientAction,
): SavedPlaceCardRequiredAuthStep | null => {
  if (action.next === "confirm-session" && action.channel === "native") {
    return "confirm-session";
  }
  if (action.next === "reload-session-once") return "reload-session-once";
  return null;
};

const isRetryableAuthAction = (action: AuthClientAction): boolean =>
  action.retryable &&
  (action.next === "retry-after-backoff" ||
    (action.next === "confirm-session" && action.channel === "native") ||
    action.next === "reload-session-once" ||
    action.next === "show-unavailable");

const validateOptionalRetryGate = (
  value: number | null | undefined,
): number | null => {
  if (value === null || value === undefined) return null;
  assertSavedPlaceCardTimestamp(value, "retryNotBeforeEpochMs");
  return value;
};

const classifyFailure = (
  completion: SavedPlaceCardFailureCompletion,
): SavedPlaceCardFailure => {
  switch (completion.kind) {
    case "outcome-unknown":
      return freezeFailure("OUTCOME_UNKNOWN", true);
    case "observed-response-invalid": {
      validateObservedStatus(completion.status);
      assertSavedPlaceCardTimestamp(completion.nowEpochMs, "nowEpochMs");
      const retryable =
        (completion.status >= 200 && completion.status <= 299) ||
        completion.status === 429 ||
        completion.status >= 500;
      return freezeFailure("OBSERVED_RESPONSE_INVALID", retryable, {
        retryNotBeforeEpochMs: retryGateForObservedInvalidResponse(
          completion.status,
          completion.nowEpochMs,
        ),
      });
    }
    case "saved-place-problem":
      return failureFromProblem(completion.problem, completion.retryNotBeforeEpochMs);
    case "proof-unavailable":
      return freezeFailure("PROOF_UNAVAILABLE", false);
    case "auth-action": {
      const retryable = isRetryableAuthAction(completion.action);
      const retryNotBeforeEpochMs = validateOptionalRetryGate(
        completion.retryNotBeforeEpochMs,
      );
      if (
        completion.action.next === "retry-after-backoff" &&
        retryNotBeforeEpochMs === null
      ) {
        return freezeFailure("AUTH_ACTION", false, {
          authAction: completion.action,
        });
      }
      return freezeFailure("AUTH_ACTION", retryable, {
        authAction: completion.action,
        retryNotBeforeEpochMs,
        requiredAuthStep: retryable
          ? requiredAuthStep(completion.action)
          : null,
      });
    }
    case "auth-transport-unavailable": {
      const retryNotBeforeEpochMs = validateOptionalRetryGate(
        completion.retryNotBeforeEpochMs,
      );
      if (
        !completion.action.retryable ||
        completion.action.cleanup !== "none" ||
        completion.action.next !== "retry-after-backoff" ||
        retryNotBeforeEpochMs === null
      ) {
        return freezeFailure("AUTH_TRANSPORT_UNAVAILABLE", false, {
          authAction: completion.action,
        });
      }
      return freezeFailure("AUTH_TRANSPORT_UNAVAILABLE", true, {
        authAction: completion.action,
        retryNotBeforeEpochMs,
      });
    }
  }
};

export function completeSavedPlaceCardSaveFailure(
  state: SavedPlaceCardClientState,
  fence: SavedPlaceCardCompletionFence,
  currentPrincipalEpoch: number,
  completion: SavedPlaceCardFailureCompletion,
): SavedPlaceCardClientState {
  const current = currentSavingState(state, currentPrincipalEpoch);
  if (!fenceCanCommit(state, current, fence)) return current;
  return toFailureState(current, classifyFailure(completion));
}

export function retrySavedPlaceCardSave(
  state: SavedPlaceCardClientState,
  input: {
    readonly currentPrincipalEpoch: number;
    readonly nowEpochMs: number;
    readonly completedAuthStep?: AuthNextStep | null;
  },
): SavedPlaceCardTransition {
  assertSavedPlaceCardPrincipalEpoch(input.currentPrincipalEpoch);
  assertSavedPlaceCardTimestamp(input.nowEpochMs, "nowEpochMs");
  if (state.phase !== "retryable-failed") {
    return Object.freeze({ state, dispatch: null });
  }
  if (state.attempt.principalEpoch !== input.currentPrincipalEpoch) {
    return Object.freeze({
      state: idleAtGeneration(state.generation),
      dispatch: null,
    });
  }
  if (
    state.failure.retryNotBeforeEpochMs !== null &&
    input.nowEpochMs < state.failure.retryNotBeforeEpochMs
  ) {
    return Object.freeze({ state, dispatch: null });
  }
  if (
    state.failure.requiredAuthStep !== null &&
    state.failure.requiredAuthStep !== input.completedAuthStep
  ) {
    return Object.freeze({ state, dispatch: null });
  }

  const dispatchSequence = state.lastDispatchSequence + 1;
  if (!Number.isSafeInteger(dispatchSequence)) {
    throw new SavedPlaceCardClientContractViolation(
      "Saved-place dispatch sequence exceeded the safe integer range",
    );
  }
  const saving: SavedPlaceCardSavingState = Object.freeze({
    phase: "saving",
    generation: state.generation,
    attempt: state.attempt,
    activeDispatchSequence: dispatchSequence,
  });
  return Object.freeze({
    state: saving,
    dispatch: dispatchFor(state.attempt, dispatchSequence),
  });
}

export const cancelSavedPlaceCardSave = (
  state: SavedPlaceCardClientState,
): SavedPlaceCardClientState =>
  state.phase === "idle" ? state : idleAtGeneration(state.generation);

export const resetSavedPlaceCardSave = cancelSavedPlaceCardSave;

export const invalidateSavedPlaceCardPrincipal = cancelSavedPlaceCardSave;
