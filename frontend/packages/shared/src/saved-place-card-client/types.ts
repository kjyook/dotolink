import type { AuthClientAction, AuthNextStep } from "../auth";
import type {
  SavedPlaceCardBatchOutcome,
  SavedPlaceCardSaveRequest,
  SavedPlaceCardProblem,
} from "../saved-place-card";

export const SAVED_PLACE_CARD_CLIENT_PHASES = [
  "idle",
  "saving",
  "succeeded",
  "retryable-failed",
  "terminal-failed",
] as const;
export type SavedPlaceCardClientPhase =
  (typeof SAVED_PLACE_CARD_CLIENT_PHASES)[number];

export const SAVED_PLACE_CARD_CLIENT_FAILURE_REASONS = [
  "OUTCOME_UNKNOWN",
  "OBSERVED_RESPONSE_INVALID",
  "RESPONSE_INCOMPLETE",
  "SAVED_PLACE_PROBLEM",
  "PROOF_UNAVAILABLE",
  "AUTH_ACTION",
  "AUTH_TRANSPORT_UNAVAILABLE",
] as const;
export type SavedPlaceCardClientFailureReason =
  (typeof SAVED_PLACE_CARD_CLIENT_FAILURE_REASONS)[number];

export type SavedPlaceCardAuthTransportAction = Pick<
  AuthClientAction,
  "channel" | "retryable" | "cleanup" | "next"
>;

export type SavedPlaceCardAuthAction =
  AuthClientAction | SavedPlaceCardAuthTransportAction;

export type SavedPlaceCardRequiredAuthStep = Extract<
  AuthNextStep,
  "confirm-session" | "reload-session-once"
>;

/** Platform UUID v4 source, invoked once for each accepted idle start. */
export type SavedPlaceCardIdempotencyKeyFactory = () => string;

export interface SavedPlaceCardCompletionFence {
  readonly generation: number;
  readonly dispatchSequence: number;
  readonly principalEpoch: number;
}

/**
 * Controller-only attempt material. It is deliberately absent from the public
 * presentation projection and must stay memory-only.
 */
export interface SavedPlaceCardFrozenAttempt {
  readonly generation: number;
  readonly principalEpoch: number;
  readonly request: SavedPlaceCardSaveRequest;
}

/** Transport work emitted by a start or explicit retry transition. */
export interface SavedPlaceCardDispatch {
  readonly fence: SavedPlaceCardCompletionFence;
  readonly request: SavedPlaceCardSaveRequest;
}

export interface SavedPlaceCardOutcomeSummary {
  readonly total: number;
  readonly created: number;
  readonly sourceAttached: number;
  readonly alreadySaved: number;
  readonly outcomes: readonly SavedPlaceCardBatchOutcome[];
}

export interface SavedPlaceCardFailure {
  readonly reason: SavedPlaceCardClientFailureReason;
  readonly retryable: boolean;
  readonly savedPlaceProblemCode: SavedPlaceCardProblem["code"] | null;
  readonly authAction: SavedPlaceCardAuthAction | null;
  readonly retryNotBeforeEpochMs: number | null;
  readonly requiredAuthStep: SavedPlaceCardRequiredAuthStep | null;
}

interface SavedPlaceCardStateBase {
  readonly phase: SavedPlaceCardClientPhase;
  readonly generation: number;
}

export interface SavedPlaceCardIdleState extends SavedPlaceCardStateBase {
  readonly phase: "idle";
}

export interface SavedPlaceCardSavingState extends SavedPlaceCardStateBase {
  readonly phase: "saving";
  readonly attempt: SavedPlaceCardFrozenAttempt;
  readonly activeDispatchSequence: number;
}

export interface SavedPlaceCardSucceededState extends SavedPlaceCardStateBase {
  readonly phase: "succeeded";
  readonly summary: SavedPlaceCardOutcomeSummary;
}

export interface SavedPlaceCardRetryableFailedState extends SavedPlaceCardStateBase {
  readonly phase: "retryable-failed";
  readonly attempt: SavedPlaceCardFrozenAttempt;
  readonly lastDispatchSequence: number;
  readonly failure: SavedPlaceCardFailure;
}

export interface SavedPlaceCardTerminalFailedState extends SavedPlaceCardStateBase {
  readonly phase: "terminal-failed";
  readonly failure: SavedPlaceCardFailure;
}

export type SavedPlaceCardClientState =
  | SavedPlaceCardIdleState
  | SavedPlaceCardSavingState
  | SavedPlaceCardSucceededState
  | SavedPlaceCardRetryableFailedState
  | SavedPlaceCardTerminalFailedState;

export interface SavedPlaceCardTransition {
  readonly state: SavedPlaceCardClientState;
  readonly dispatch: SavedPlaceCardDispatch | null;
}

export type SavedPlaceCardFailureCompletion =
  | { readonly kind: "outcome-unknown" }
  | {
      readonly kind: "observed-response-invalid";
      readonly status: number;
      readonly nowEpochMs: number;
    }
  | {
      readonly kind: "saved-place-problem";
      readonly problem: SavedPlaceCardProblem;
      readonly retryNotBeforeEpochMs?: number | null;
    }
  | { readonly kind: "proof-unavailable" }
  | {
      readonly kind: "auth-action";
      readonly action: AuthClientAction;
      readonly retryNotBeforeEpochMs?: number | null;
    }
  | {
      readonly kind: "auth-transport-unavailable";
      readonly action: SavedPlaceCardAuthTransportAction;
      readonly retryNotBeforeEpochMs: number;
    };

export interface SavedPlaceCardPublicFailure {
  readonly reason: SavedPlaceCardClientFailureReason;
  readonly retryable: boolean;
  readonly savedPlaceProblemCode: SavedPlaceCardProblem["code"] | null;
  readonly authAction: SavedPlaceCardAuthAction | null;
  readonly retryNotBeforeEpochMs: number | null;
  readonly requiredAuthStep: SavedPlaceCardRequiredAuthStep | null;
}

export interface SavedPlaceCardPublicState {
  readonly phase: SavedPlaceCardClientPhase;
  readonly busy: boolean;
  readonly canRetry: boolean;
  readonly summary: SavedPlaceCardOutcomeSummary | null;
  readonly failure: SavedPlaceCardPublicFailure | null;
}
