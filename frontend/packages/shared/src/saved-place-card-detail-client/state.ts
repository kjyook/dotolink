import {admitClientDetailIdentity, type ClientSavedPlaceDetailInput} from './neutral';
import {
  projectSavedPlaceCardDetailConfirmationProgress,
  savedPlaceCardDetailConfirmationSeconds,
} from "./confirmation";
import type { AuthChannel } from "../auth";
import type {
  SavedPlaceCardDetailV2RequestFailure,
} from "../saved-place-card-query";
import {
  projectSavedPlaceCardDetailAuthProblem,
  projectSavedPlaceCardDetailConfirmedSession,
  projectSavedPlaceCardDetailRecoveryFailure,
  type SavedPlaceCardDetailAuthProjectionInput,
} from "./auth";
import {
  activateSavedPlaceCardDetailExternalAction,
  activateSavedPlaceCardDetailPlaceholder,
  createSavedPlaceCardDetailBackIntent,
  createSavedPlaceCardDetailOpenerFailureEffect,
} from "./actions";
import { SAVED_PLACE_CARD_DETAIL_COPY } from "./copy";
import {
  SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES,
  SAVED_PLACE_CARD_DETAIL_POLL_CEILING_MS,
  SAVED_PLACE_CARD_DETAIL_POLL_INTERVAL_MS,
  admitSavedPlaceCardDetailResponseIdentity,
  buildSavedPlaceCardDetailRequestPath,
} from "./policy";
import {
  projectSavedPlaceCardDetailPreparingDelayed,
  projectSavedPlaceCardDetailPresentation,
  reconcileSavedPlaceCardDetailDisclosure,
  toggleSavedPlaceCardDetailDisclosure,
  type SavedPlaceCardDetailPresentationInput,
} from "./presentation";
import type {
  SavedPlaceCardDetailAuthOperationFence,
  SavedPlaceCardDetailAuthPresentation,
  SavedPlaceCardDetailAuthRuntimeIntent,
  SavedPlaceCardDetailCleanupReason,
  SavedPlaceCardDetailClientState,
  SavedPlaceCardDetailDispatch,
  SavedPlaceCardDetailDisclosureTarget,
  SavedPlaceCardDetailDirectionsAction,
  SavedPlaceCardDetailEffect,
  SavedPlaceCardDetailExternalAction,
  SavedPlaceCardDetailPlaceholderControlId,
  SavedPlaceCardDetailPollState,
  SavedPlaceCardDetailRequestCause,
  SavedPlaceCardDetailRequestFence,
  SavedPlaceCardDetailTransition,
  SavedPlaceCardDetailTransportRuntimeEffect,
} from "./types";

const EMPTY_POLL: SavedPlaceCardDetailPollState = Object.freeze({
  confirmationElapsedSeconds: 0,
  t0EpochMs: null,
  boundaryEpochMs: null,
  nextAnchoredSlotIndex: 1,
  logicalDispatchCount: 0,
});

const assertNonnegativeSafeInteger = (value: number, label: string): void => {
  if (!Number.isSafeInteger(value) || value < 0) {
    throw new RangeError(`${label} must be a non-negative safe integer`);
  }
};

const nextSafeInteger = (value: number, label: string): number => {
  const next = value + 1;
  if (!Number.isSafeInteger(next)) {
    throw new RangeError(`${label} exceeded the safe integer range`);
  }
  return next;
};

const transition = (
  state: SavedPlaceCardDetailClientState,
  options: {
    readonly dispatch?: SavedPlaceCardDetailDispatch | null;
    readonly effect?: SavedPlaceCardDetailEffect | null;
    readonly rootIntent?: SavedPlaceCardDetailTransition["rootIntent"];
    readonly authRuntime?: SavedPlaceCardDetailAuthRuntimeIntent | null;
    readonly transportRuntime?: SavedPlaceCardDetailTransportRuntimeEffect | null;
  } = {},
): SavedPlaceCardDetailTransition =>
  Object.freeze({
    state,
    dispatch: options.dispatch ?? null,
    effect: options.effect ?? null,
    rootIntent: options.rootIntent ?? null,
    authRuntime: options.authRuntime ?? null,
    transportRuntime: options.transportRuntime ?? null,
  });

const abortFor = (
  state: SavedPlaceCardDetailClientState,
): SavedPlaceCardDetailTransportRuntimeEffect | null =>
  state.activeRequest === null
    ? null
    : Object.freeze({
        type: "ABORT_DETAIL_REQUEST",
        fence: state.activeRequest.fence,
      });

const sameRequestFence = (
  left: SavedPlaceCardDetailRequestFence,
  right: SavedPlaceCardDetailRequestFence,
): boolean =>
  left.cardId === right.cardId &&
  left.principalEpoch === right.principalEpoch &&
  left.detailGeneration === right.detailGeneration &&
  left.logicalDispatch === right.logicalDispatch;

const sameAuthFence = (
  left: SavedPlaceCardDetailAuthOperationFence | null,
  right: SavedPlaceCardDetailAuthOperationFence,
): boolean =>
  left !== null &&
  left.cardId === right.cardId &&
  left.principalEpoch === right.principalEpoch &&
  left.detailGeneration === right.detailGeneration;

const requestFor = (
  state: SavedPlaceCardDetailClientState,
  cause: SavedPlaceCardDetailRequestCause,
  logicalDispatch: number,
  anchoredSlotIndex: number | null,
): SavedPlaceCardDetailDispatch => {
  if (state.canonicalCardId === null) {
    throw new RangeError("a canonical card ID is required for dispatch");
  }
  return Object.freeze({
    type: "DISPATCH_DETAIL_GET",
    cause,
    fence: Object.freeze({
      cardId: state.canonicalCardId,
      principalEpoch: state.principalEpoch,
      detailGeneration: state.detailGeneration,
      logicalDispatch,
    }),
    path: buildSavedPlaceCardDetailRequestPath(state.canonicalCardId),
    alreadyRanAutomaticAuth: state.alreadyRanAutomaticAuth,
    anchoredSlotIndex,
  });
};

const inactiveState = (
  principalEpoch: number,
  detailGeneration: number,
  openerAttemptGeneration: number,
  noticeGeneration: number = 0,
): SavedPlaceCardDetailClientState =>
  Object.freeze({
    phase: "INITIAL_LOADING",
    canonicalCardId: null,
    invalidTarget: false,
    invalidCardIdInput: null,
    principalEpoch,
    detailGeneration,
    alreadyRanAutomaticAuth: false,
    presentation: null,
    auth: null,
    authOperationFence: null,
    activeRequest: null,
    poll: EMPTY_POLL,
    notice: null,
    noticeGeneration,
    openerAttemptGeneration,
    focusTarget: null,
  });

export function createSavedPlaceCardDetailClientState(
  principalEpoch: number,
): SavedPlaceCardDetailClientState {
  assertNonnegativeSafeInteger(principalEpoch, "principalEpoch");
  return inactiveState(principalEpoch, 0, 0);
}

export interface StartSavedPlaceCardDetailInput {
  readonly cardId: unknown;
  readonly principalEpoch: number;
  readonly cause?: "INITIAL" | "FOREGROUND_RESUME";
}

interface StartSavedPlaceCardDetailRequestInput {
  readonly cardId: unknown;
  readonly principalEpoch: number;
  readonly cause: Exclude<SavedPlaceCardDetailRequestCause, "POLL">;
  readonly alreadyRanAutomaticAuth: boolean;
}

const startSavedPlaceCardDetailRequest = (
  state: SavedPlaceCardDetailClientState,
  input: StartSavedPlaceCardDetailRequestInput,
): SavedPlaceCardDetailTransition => {
  assertNonnegativeSafeInteger(input.principalEpoch, "principalEpoch");
  const detailGeneration = nextSafeInteger(
    state.detailGeneration,
    "detailGeneration",
  );
  const openerAttemptGeneration = nextSafeInteger(
    state.openerAttemptGeneration,
    "openerAttemptGeneration",
  );
  const transportRuntime = abortFor(state);
  let path: string;
  try {
    path = buildSavedPlaceCardDetailRequestPath(input.cardId);
  } catch {
    return transition(
      Object.freeze({
        ...inactiveState(
          input.principalEpoch,
          detailGeneration,
          openerAttemptGeneration,
          state.noticeGeneration,
        ),
        phase: "DETAIL_GET_FAILED",
        invalidTarget: true,
        invalidCardIdInput: input.cardId,
      }),
      { transportRuntime },
    );
  }
  const canonicalCardId = path.slice(
    path.lastIndexOf("/") + 1,
  );
  const base: SavedPlaceCardDetailClientState = Object.freeze({
    phase: "INITIAL_LOADING",
    canonicalCardId,
    invalidTarget: false,
    invalidCardIdInput: null,
    principalEpoch: input.principalEpoch,
    detailGeneration,
    alreadyRanAutomaticAuth: input.alreadyRanAutomaticAuth,
    presentation: null,
    auth: null,
    authOperationFence: null,
    activeRequest: null,
    poll: Object.freeze({
      ...EMPTY_POLL,
      logicalDispatchCount: 1,
    }),
    notice: null,
    noticeGeneration: state.noticeGeneration,
    openerAttemptGeneration,
    focusTarget: null,
  });
  const dispatch = requestFor(
    base,
    input.cause,
    1,
    null,
  );
  return transition(Object.freeze({ ...base, activeRequest: dispatch }), {
    dispatch,
    transportRuntime,
  });
};

export function startSavedPlaceCardDetail(
  state: SavedPlaceCardDetailClientState,
  input: StartSavedPlaceCardDetailInput,
): SavedPlaceCardDetailTransition {
  assertNonnegativeSafeInteger(input.principalEpoch, "principalEpoch");
  if (input.principalEpoch !== state.principalEpoch) {
    return cleanupSavedPlaceCardDetail(
      state,
      "PRINCIPAL_CHANGE",
      input.principalEpoch,
    );
  }
  const cause = input.cause ?? "INITIAL";
  if (cause !== "INITIAL" && cause !== "FOREGROUND_RESUME") {
    return transition(state);
  }
  let requestedCanonicalCardId: string | null = null;
  try {
    const path = buildSavedPlaceCardDetailRequestPath(input.cardId);
    requestedCanonicalCardId = path.slice(path.lastIndexOf("/") + 1);
  } catch {
    // The request helper below owns the exact local invalid-target projection.
  }

  if (cause === "FOREGROUND_RESUME") {
    const isRetainedBackgroundTarget =
      requestedCanonicalCardId !== null &&
      state.phase === "INITIAL_LOADING" &&
      state.canonicalCardId === requestedCanonicalCardId &&
      state.principalEpoch === input.principalEpoch &&
      state.presentation === null &&
      state.auth === null &&
      state.activeRequest === null;
    if (!isRetainedBackgroundTarget) return transition(state);
  } else if (
    requestedCanonicalCardId !== null &&
    state.canonicalCardId === requestedCanonicalCardId &&
    state.principalEpoch === input.principalEpoch
  ) {
    return transition(state);
  }

  return startSavedPlaceCardDetailRequest(state, {
    cardId: input.cardId,
    principalEpoch: input.principalEpoch,
    cause,
    alreadyRanAutomaticAuth: false,
  });
}

const failDetail = (
  state: SavedPlaceCardDetailClientState,
): SavedPlaceCardDetailClientState =>
  Object.freeze({
    ...state,
    phase: "DETAIL_GET_FAILED",
    presentation: null,
    auth: null,
    authOperationFence: null,
    activeRequest: null,
    poll: EMPTY_POLL,
    notice: null,
    focusTarget: null,
  });

const safeBoundary = (t0EpochMs: number): number => {
  assertNonnegativeSafeInteger(t0EpochMs, "completedAtEpochMs");
  const boundary = t0EpochMs + SAVED_PLACE_CARD_DETAIL_POLL_CEILING_MS;
  if (!Number.isSafeInteger(boundary)) {
    throw new RangeError("poll boundary exceeded the safe integer range");
  }
  return boundary;
};

const advanceConfirmation = (
  state: SavedPlaceCardDetailClientState,
  nowEpochMs: number,
): SavedPlaceCardDetailClientState => {
  if (state.presentation === null || state.poll.t0EpochMs === null) return state;
  const elapsedSeconds = savedPlaceCardDetailConfirmationSeconds(
    state.poll.t0EpochMs, nowEpochMs, state.poll.confirmationElapsedSeconds,
  );
  const presentation = projectSavedPlaceCardDetailConfirmationProgress(state.presentation, elapsedSeconds);
  if (presentation === state.presentation && elapsedSeconds === state.poll.confirmationElapsedSeconds) return state;
  return Object.freeze({
    ...state, presentation,
    poll: Object.freeze({ ...state.poll, confirmationElapsedSeconds: elapsedSeconds }),
  });
};

const delayedState = (
  state: SavedPlaceCardDetailClientState,
  stoppedAtEpochMs: number,
): SavedPlaceCardDetailClientState => {
  if (state.presentation === null || state.presentation.phase !== "PREPARING") {
    return state;
  }
  const elapsedSeconds = state.poll.t0EpochMs === null ? 0 :
    savedPlaceCardDetailConfirmationSeconds(state.poll.t0EpochMs, stoppedAtEpochMs, state.poll.confirmationElapsedSeconds);
  return Object.freeze({
    ...state,
    phase: "PREPARING_DELAYED",
    poll: Object.freeze({ ...state.poll, confirmationElapsedSeconds: elapsedSeconds }),
    presentation: projectSavedPlaceCardDetailPreparingDelayed(
      state.presentation,
      elapsedSeconds,
    ),
    activeRequest: null,
    auth: null,
    authOperationFence: null,
    focusTarget: null,
  });
};

const retryablePollFailure = (
  state: SavedPlaceCardDetailClientState,
  failure: SavedPlaceCardDetailV2RequestFailure,
): boolean =>
  failure.retryable &&
  state.activeRequest?.cause === "POLL" &&
  state.presentation?.phase === "PREPARING";

export interface CompleteSavedPlaceCardDetailInput {
  readonly fence: SavedPlaceCardDetailRequestFence;
  readonly result: ClientSavedPlaceDetailInput;
  readonly completedAtEpochMs: number;
  readonly presentation?: SavedPlaceCardDetailPresentationInput;
}

export function completeSavedPlaceCardDetail(
  state: SavedPlaceCardDetailClientState,
  input: CompleteSavedPlaceCardDetailInput,
): SavedPlaceCardDetailTransition {
  assertNonnegativeSafeInteger(input.completedAtEpochMs, "completedAtEpochMs");
  if (
    state.activeRequest === null ||
    !sameRequestFence(state.activeRequest.fence, input.fence)
  ) {
    return transition(state);
  }
  if (
    state.poll.boundaryEpochMs !== null &&
    input.completedAtEpochMs >= state.poll.boundaryEpochMs
  ) {
    return timeoutSavedPlaceCardDetailPolling(state);
  }

  let result = input.result;
  if (result.kind === "DETAIL_RESPONSE") {
    result = admitClientDetailIdentity(
      result.response,
      input.fence.cardId,
    );
  }
  if (result.kind === "DETAIL_REQUEST_FAILURE") {
    if (retryablePollFailure(state, result.failure)) {
      const withoutRequest = Object.freeze({
        ...state,
        activeRequest: null,
      });
      return transition(
        state.poll.logicalDispatchCount >=
          SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES
          ? delayedState(withoutRequest, input.completedAtEpochMs)
          : advanceConfirmation(withoutRequest, input.completedAtEpochMs),
      );
    }
    return transition(failDetail(state));
  }

  const presentationInput: SavedPlaceCardDetailPresentationInput | undefined =
    (result.response.schemaVersion === "saved-place-detail.neutral.v2" ? null : result.response.schemaVersion === "pinpop-saved-place-card-detail.v3"
      ? result.response.origin === "KAKAO_VERIFIED" ? result.response.detail.placeEnrichment : null
      : result.response.placeEnrichment)?.businessHours.status === "AVAILABLE"
      ? Object.freeze({
          ...input.presentation,
          currentEpochMs: input.completedAtEpochMs,
        })
      : input.presentation;
  const projected = projectSavedPlaceCardDetailPresentation(
    result.response,
    presentationInput,
  );
  const reconciled = reconcileSavedPlaceCardDetailDisclosure(
    state.presentation,
    projected,
  );
  if (projected.phase === "PREPARING") {
    const t0EpochMs = state.poll.t0EpochMs ?? input.completedAtEpochMs;
    const preparing: SavedPlaceCardDetailClientState = Object.freeze({
      ...state,
      phase: "PREPARING",
      presentation: reconciled.presentation,
      auth: null,
      authOperationFence: null,
      activeRequest: null,
      poll: Object.freeze({
        confirmationElapsedSeconds: state.poll.confirmationElapsedSeconds,
        t0EpochMs,
        boundaryEpochMs:
          state.poll.boundaryEpochMs ?? safeBoundary(t0EpochMs),
        nextAnchoredSlotIndex: state.poll.nextAnchoredSlotIndex,
        logicalDispatchCount: state.poll.logicalDispatchCount,
      }),
      focusTarget: reconciled.focusTarget,
    });
    return transition(
      preparing.poll.logicalDispatchCount >=
        SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES
        ? delayedState(preparing, input.completedAtEpochMs)
        : advanceConfirmation(preparing, input.completedAtEpochMs),
    );
  }

  return transition(
    Object.freeze({
      ...state,
      phase: projected.phase,
      presentation: reconciled.presentation,
      auth: null,
      authOperationFence: null,
      activeRequest: null,
      poll: EMPTY_POLL,
      focusTarget: reconciled.focusTarget,
    }),
  );
}

export interface SavedPlaceCardDetailPollTimerFence {
  readonly cardId: string;
  readonly principalEpoch: number;
  readonly detailGeneration: number;
  readonly t0EpochMs: number;
}

export interface SavedPlaceCardDetailPollSchedule {
  readonly kind: "SLOT" | "BOUNDARY";
  readonly epochMs: number;
  readonly slotIndex: number | null;
  readonly fence: SavedPlaceCardDetailPollTimerFence;
}

const samePollTimerFence = (
  state: SavedPlaceCardDetailClientState,
  fence: SavedPlaceCardDetailPollTimerFence,
): boolean =>
  state.canonicalCardId === fence.cardId &&
  state.principalEpoch === fence.principalEpoch &&
  state.detailGeneration === fence.detailGeneration &&
  state.poll.t0EpochMs === fence.t0EpochMs;

export interface SavedPlaceCardDetailConfirmationSchedule {
  readonly epochMs: number;
  readonly fence: SavedPlaceCardDetailPollTimerFence;
}

export function selectSavedPlaceCardDetailConfirmationSchedule(
  state: SavedPlaceCardDetailClientState,
): SavedPlaceCardDetailConfirmationSchedule | null {
  const { t0EpochMs, boundaryEpochMs, confirmationElapsedSeconds } = state.poll;
  if (state.phase !== "PREPARING" || state.canonicalCardId === null ||
    t0EpochMs === null || boundaryEpochMs === null || confirmationElapsedSeconds >= 12 ||
    !state.presentation?.infoGrid.some((cell) => cell.confirmationProgress !== null)) return null;
  return Object.freeze({
    epochMs: t0EpochMs + (confirmationElapsedSeconds + 1) * 1_000,
    fence: Object.freeze({
      cardId: state.canonicalCardId, principalEpoch: state.principalEpoch,
      detailGeneration: state.detailGeneration, t0EpochMs,
    }),
  });
}

export function tickSavedPlaceCardDetailConfirmation(
  state: SavedPlaceCardDetailClientState,
  schedule: SavedPlaceCardDetailConfirmationSchedule,
  firedAtEpochMs: number,
): SavedPlaceCardDetailTransition {
  if (!Number.isSafeInteger(firedAtEpochMs) || firedAtEpochMs < 0 ||
    !samePollTimerFence(state, schedule.fence) || state.phase !== "PREPARING" ||
    state.poll.boundaryEpochMs === null) return transition(state);
  if (firedAtEpochMs >= state.poll.boundaryEpochMs) return timeoutSavedPlaceCardDetailPolling(state);
  return transition(advanceConfirmation(state, firedAtEpochMs));
}

export function selectSavedPlaceCardDetailNextPollSchedule(
  state: SavedPlaceCardDetailClientState,
): SavedPlaceCardDetailPollSchedule | null {
  const { t0EpochMs, boundaryEpochMs, nextAnchoredSlotIndex } = state.poll;
  if (
    state.phase !== "PREPARING" ||
    state.canonicalCardId === null ||
    t0EpochMs === null ||
    boundaryEpochMs === null
  ) {
    return null;
  }
  const fence = Object.freeze({
    cardId: state.canonicalCardId,
    principalEpoch: state.principalEpoch,
    detailGeneration: state.detailGeneration,
    t0EpochMs,
  });
  if (nextAnchoredSlotIndex <= 5) {
    return Object.freeze({
      kind: "SLOT",
      epochMs:
        t0EpochMs +
        nextAnchoredSlotIndex * SAVED_PLACE_CARD_DETAIL_POLL_INTERVAL_MS,
      slotIndex: nextAnchoredSlotIndex,
      fence,
    });
  }
  return Object.freeze({
    kind: "BOUNDARY",
    epochMs: boundaryEpochMs,
    slotIndex: null,
    fence,
  });
}

export function selectSavedPlaceCardDetailPollBoundarySchedule(
  state: SavedPlaceCardDetailClientState,
): SavedPlaceCardDetailPollSchedule | null {
  if (
    state.phase !== "PREPARING" ||
    state.canonicalCardId === null ||
    state.poll.t0EpochMs === null ||
    state.poll.boundaryEpochMs === null
  ) {
    return null;
  }
  return Object.freeze({
    kind: "BOUNDARY",
    epochMs: state.poll.boundaryEpochMs,
    slotIndex: null,
    fence: Object.freeze({
      cardId: state.canonicalCardId,
      principalEpoch: state.principalEpoch,
      detailGeneration: state.detailGeneration,
      t0EpochMs: state.poll.t0EpochMs,
    }),
  });
}

export function reachSavedPlaceCardDetailPollSlot(
  state: SavedPlaceCardDetailClientState,
  schedule: SavedPlaceCardDetailPollSchedule,
  firedAtEpochMs: number,
): SavedPlaceCardDetailTransition {
  assertNonnegativeSafeInteger(firedAtEpochMs, "firedAtEpochMs");
  const slotIndex = schedule.slotIndex;
  if (
    schedule.kind !== "SLOT" ||
    !samePollTimerFence(state, schedule.fence) ||
    state.phase !== "PREPARING" ||
    state.poll.t0EpochMs === null ||
    state.poll.boundaryEpochMs === null ||
    slotIndex === null ||
    !Number.isInteger(slotIndex) ||
    slotIndex < 1 ||
    slotIndex > 5 ||
    slotIndex !== state.poll.nextAnchoredSlotIndex
  ) {
    return transition(state);
  }
  if (firedAtEpochMs >= state.poll.boundaryEpochMs) {
    return timeoutSavedPlaceCardDetailPolling(state);
  }
  const expectedEpochMs =
    state.poll.t0EpochMs +
    slotIndex * SAVED_PLACE_CARD_DETAIL_POLL_INTERVAL_MS;
  if (firedAtEpochMs < expectedEpochMs) return transition(state);

  let nextAnchoredSlotIndex = slotIndex + 1;
  while (
    nextAnchoredSlotIndex <= 5 &&
    state.poll.t0EpochMs +
      nextAnchoredSlotIndex * SAVED_PLACE_CARD_DETAIL_POLL_INTERVAL_MS <=
      firedAtEpochMs
  ) {
    nextAnchoredSlotIndex += 1;
  }
  const advancedPoll = Object.freeze({
    ...state.poll,
    nextAnchoredSlotIndex,
  });
  if (
    firedAtEpochMs !== expectedEpochMs ||
    state.activeRequest !== null
  ) {
    return transition(Object.freeze({ ...state, poll: advancedPoll }));
  }
  if (
    state.poll.logicalDispatchCount >=
    SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES
  ) {
    return transition(delayedState(Object.freeze({ ...state, poll: advancedPoll }), firedAtEpochMs));
  }
  const logicalDispatch = state.poll.logicalDispatchCount + 1;
  const withPoll: SavedPlaceCardDetailClientState = Object.freeze({
    ...state,
    poll: Object.freeze({
      ...advancedPoll,
      logicalDispatchCount: logicalDispatch,
    }),
  });
  const dispatch = requestFor(
    withPoll,
    "POLL",
    logicalDispatch,
    slotIndex,
  );
  return transition(Object.freeze({ ...withPoll, activeRequest: dispatch }), {
    dispatch,
  });
}

export function reachSavedPlaceCardDetailPollBoundary(
  state: SavedPlaceCardDetailClientState,
  schedule: SavedPlaceCardDetailPollSchedule,
  firedAtEpochMs: number,
): SavedPlaceCardDetailTransition {
  assertNonnegativeSafeInteger(firedAtEpochMs, "firedAtEpochMs");
  if (
    schedule.kind !== "BOUNDARY" ||
    !samePollTimerFence(state, schedule.fence) ||
    state.phase !== "PREPARING" ||
    state.poll.boundaryEpochMs === null ||
    firedAtEpochMs < state.poll.boundaryEpochMs
  ) {
    return transition(state);
  }
  return timeoutSavedPlaceCardDetailPolling(state);
}

const timeoutSavedPlaceCardDetailPolling = (
  state: SavedPlaceCardDetailClientState,
): SavedPlaceCardDetailTransition => {
  return transition(delayedState(state, state.poll.boundaryEpochMs!), {
    transportRuntime: abortFor(state),
  });
};

export interface SettleSavedPlaceCardDetailTimestampInput {
  readonly schedule: SavedPlaceCardDetailPollSchedule;
  readonly firedAtEpochMs: number;
  readonly completion?: CompleteSavedPlaceCardDetailInput;
}

export function settleSavedPlaceCardDetailTimestamp(
  state: SavedPlaceCardDetailClientState,
  input: SettleSavedPlaceCardDetailTimestampInput,
): SavedPlaceCardDetailTransition {
  if (
    input.completion !== undefined &&
    input.completion.completedAtEpochMs !== input.firedAtEpochMs
  ) {
    throw new RangeError(
      "coincident completion must use the timer callback epoch",
    );
  }
  if (!samePollTimerFence(state, input.schedule.fence)) {
    return transition(state);
  }
  if (input.schedule.kind === "BOUNDARY") {
    return reachSavedPlaceCardDetailPollBoundary(
      state,
      input.schedule,
      input.firedAtEpochMs,
    );
  }
  const reduced =
    input.completion === undefined
      ? transition(state)
      : completeSavedPlaceCardDetail(state, input.completion);
  return reachSavedPlaceCardDetailPollSlot(
    reduced.state,
    input.schedule,
    input.firedAtEpochMs,
  );
}

export function retrySavedPlaceCardDetail(
  state: SavedPlaceCardDetailClientState,
  nowEpochMs?: number,
): SavedPlaceCardDetailTransition {
  if (state.phase === "AUTH_RETRYABLE") {
    const action = state.auth?.action;
    if (action?.type !== "RETRY" || state.canonicalCardId === null) {
      return transition(state);
    }
    if (
      action.retryNotBeforeEpochMs !== null &&
      (nowEpochMs === undefined ||
        !Number.isFinite(nowEpochMs) ||
        nowEpochMs < 0 ||
        nowEpochMs < action.retryNotBeforeEpochMs)
    ) {
      return transition(state);
    }
    return startSavedPlaceCardDetailRequest(state, {
      cardId: state.canonicalCardId,
      principalEpoch: state.principalEpoch,
      cause: "MANUAL_RETRY",
      alreadyRanAutomaticAuth: state.alreadyRanAutomaticAuth,
    });
  }
  if (state.phase !== "DETAIL_GET_FAILED") return transition(state);
  return startSavedPlaceCardDetailRequest(state, {
    cardId: state.invalidTarget
      ? state.invalidCardIdInput
      : state.canonicalCardId,
    principalEpoch: state.principalEpoch,
    cause: "MANUAL_RETRY",
    alreadyRanAutomaticAuth: state.alreadyRanAutomaticAuth,
  });
}

export function toggleSavedPlaceCardDetail(
  state: SavedPlaceCardDetailClientState,
  target: SavedPlaceCardDetailDisclosureTarget,
): SavedPlaceCardDetailTransition {
  if (state.presentation === null) return transition(state);
  const presentation = toggleSavedPlaceCardDetailDisclosure(
    state.presentation,
    target,
  );
  if (presentation === state.presentation) return transition(state);
  return transition(
    Object.freeze({ ...state, presentation, focusTarget: null }),
  );
}

const nextNotice = (
  state: SavedPlaceCardDetailClientState,
  effect: Extract<SavedPlaceCardDetailEffect, { type: "SHOW_LOCAL_NOTICE" }>,
): SavedPlaceCardDetailClientState => {
  const noticeGeneration = nextSafeInteger(
    state.noticeGeneration,
    "noticeGeneration",
  );
  return Object.freeze({
    ...state,
    noticeGeneration,
    notice: Object.freeze({
      generation: noticeGeneration,
      message: effect.message,
      durationMs: effect.durationMs,
    }),
  });
};

export function activateSavedPlaceCardDetailPlaceholderControl(
  state: SavedPlaceCardDetailClientState,
  controlId: SavedPlaceCardDetailPlaceholderControlId,
): SavedPlaceCardDetailTransition {
  if (
    state.presentation === null ||
    !state.presentation.placeholderControls.some(
      (control) => control.id === controlId,
    )
  ) {
    return transition(state);
  }
  const effect = activateSavedPlaceCardDetailPlaceholder(controlId);
  if (effect.type !== "SHOW_LOCAL_NOTICE") return transition(state);
  return transition(nextNotice(state, effect), { effect });
}

const availableExternalActions = (
  state: SavedPlaceCardDetailClientState,
): readonly SavedPlaceCardDetailExternalAction[] => {
  if (state.presentation === null) return Object.freeze([]);
  return Object.freeze([
    state.presentation.representativeSourceAction,
    ...(state.presentation.providerMapAction ? [state.presentation.providerMapAction] : []),
    ...((state.presentation.directionsAction.id === "OPEN_KAKAO_SEARCH" || state.presentation.directionsAction.id === "OPEN_NAVER_MAP")
      ? [state.presentation.directionsAction]
      : []),
    ...state.presentation.webInformation.units.flatMap((unit) => [
      ...unit.citations,
    ]),
    ...state.presentation.infoGrid.flatMap((cell) => cell.disclosure?.citations ?? []),
  ]);
};

const sameExternalAction = (
  left: SavedPlaceCardDetailExternalAction,
  right: SavedPlaceCardDetailExternalAction,
): boolean =>
  left.id === right.id &&
  left.target === right.target &&
  left.label === right.label &&
  left.url === right.url;

/** Admission is pure; the visible platform session owns the one-shot callback lease. */
export function activateSavedPlaceCardDetailDirections(
  state: SavedPlaceCardDetailClientState,
  action: SavedPlaceCardDetailDirectionsAction,
): SavedPlaceCardDetailTransition {
  const current = state.presentation?.directionsAction;
  if (
    state.auth !== null ||
    state.presentation === null ||
    state.phase !== state.presentation.phase ||
    action.id !== "START_SAVED_PLACE_WALKING_ROUTE" ||
    current?.id !== "START_SAVED_PLACE_WALKING_ROUTE" ||
    state.canonicalCardId === null ||
    current.cardId !== state.canonicalCardId ||
    action.cardId !== current.cardId ||
    action.label !== current.label
  )
    return transition(state);
  return transition(Object.freeze({ ...state }), {
    rootIntent: Object.freeze({
      type: "START_SAVED_PLACE_WALKING_ROUTE",
      cardId: current.cardId,
    }),
  });
}

export function activateSavedPlaceCardDetailExternal(
  state: SavedPlaceCardDetailClientState,
  action: SavedPlaceCardDetailExternalAction,
): SavedPlaceCardDetailTransition {
  if (!availableExternalActions(state).some((item) => sameExternalAction(item, action))) {
    return transition(state);
  }
  const openerAttemptGeneration = nextSafeInteger(
    state.openerAttemptGeneration,
    "openerAttemptGeneration",
  );
  const effect = activateSavedPlaceCardDetailExternalAction(
    action,
    openerAttemptGeneration,
  );
  return transition(
    Object.freeze({ ...state, openerAttemptGeneration }),
    { effect },
  );
}

export function rejectSavedPlaceCardDetailNativeOpener(
  state: SavedPlaceCardDetailClientState,
  openerAttemptGeneration: number,
): SavedPlaceCardDetailTransition {
  if (
    openerAttemptGeneration !== state.openerAttemptGeneration ||
    state.presentation === null
  ) {
    return transition(state);
  }
  const effect = createSavedPlaceCardDetailOpenerFailureEffect();
  if (effect.type !== "SHOW_LOCAL_NOTICE") return transition(state);
  return transition(nextNotice(state, effect), { effect });
}

export function expireSavedPlaceCardDetailNotice(
  state: SavedPlaceCardDetailClientState,
  noticeGeneration: number,
): SavedPlaceCardDetailTransition {
  if (state.notice?.generation !== noticeGeneration) return transition(state);
  return transition(Object.freeze({ ...state, notice: null }));
}

export interface ApplySavedPlaceCardDetailAuthInput {
  readonly fence: SavedPlaceCardDetailRequestFence;
  readonly code: SavedPlaceCardDetailAuthProjectionInput["code"];
  readonly channel: SavedPlaceCardDetailAuthProjectionInput["channel"];
  readonly retryNotBeforeEpochMs?: number | null;
  readonly principalEpochAfterCleanup: number;
}

export function applySavedPlaceCardDetailAuth(
  state: SavedPlaceCardDetailClientState,
  input: ApplySavedPlaceCardDetailAuthInput,
): SavedPlaceCardDetailTransition {
  assertNonnegativeSafeInteger(
    input.principalEpochAfterCleanup,
    "principalEpochAfterCleanup",
  );
  if (
    state.activeRequest === null ||
    !sameRequestFence(state.activeRequest.fence, input.fence) ||
    state.canonicalCardId === null
  ) {
    return transition(state);
  }
  const auth = projectSavedPlaceCardDetailAuthProblem({
    code: input.code,
    channel: input.channel,
    alreadyRanAutomaticAuth: state.alreadyRanAutomaticAuth,
    retryNotBeforeEpochMs: input.retryNotBeforeEpochMs,
  });
  const detailGeneration = nextSafeInteger(
    state.detailGeneration,
    "detailGeneration",
  );
  const openerAttemptGeneration = nextSafeInteger(
    state.openerAttemptGeneration,
    "openerAttemptGeneration",
  );
  if (
    input.principalEpochAfterCleanup !== state.principalEpoch &&
    auth.cleanup === "none"
  ) {
    return transition(
      inactiveState(
        input.principalEpochAfterCleanup,
        detailGeneration,
        openerAttemptGeneration,
        state.noticeGeneration,
      ),
    );
  }
  const authOperationFence: SavedPlaceCardDetailAuthOperationFence =
    Object.freeze({
      cardId: state.canonicalCardId,
      principalEpoch: input.principalEpochAfterCleanup,
      detailGeneration,
    });
  const next: SavedPlaceCardDetailClientState = Object.freeze({
    ...state,
    phase: auth.phase,
    principalEpoch: input.principalEpochAfterCleanup,
    detailGeneration,
    presentation: null,
    auth,
    authOperationFence,
    activeRequest: null,
    poll: EMPTY_POLL,
    notice: null,
    openerAttemptGeneration,
    focusTarget: null,
  });
  const authRuntime =
    auth.sourceProjection.result === "auto-auth-once"
      ? Object.freeze({
          type: "RUN_AUTOMATIC_AUTH" as const,
          operation: auth.sourceProjection.operation,
          fence: authOperationFence,
        })
      : null;
  return transition(next, { authRuntime });
}

export function activateSavedPlaceCardDetailAuthAction(
  state: SavedPlaceCardDetailClientState,
  channel: AuthChannel,
): SavedPlaceCardDetailTransition {
  const action = state.auth?.action;
  const fence = state.authOperationFence;
  if (
    action === null ||
    action === undefined ||
    state.auth?.channel !== channel
  ) {
    return transition(state);
  }
  if (action.type === "RETRY") return transition(state);
  if (action.type === "CONFIRM_SESSION") {
    if (channel !== "native" || fence === null) return transition(state);
    return transition(state, {
      authRuntime: Object.freeze({
        type: "CONFIRM_SESSION",
        fence,
      }),
    });
  }
  const authRuntime: SavedPlaceCardDetailAuthRuntimeIntent =
    action.type === "LOGIN"
      ? channel === "native"
        ? Object.freeze({
            type: "LOGIN",
            channel,
            returnTarget: "archive",
          })
        : Object.freeze({ type: "LOGIN", channel })
      : channel === "native"
        ? Object.freeze({
            type: "SHOW_POLICY_CONSENT",
            channel,
            returnTarget: "archive",
          })
        : Object.freeze({ type: "SHOW_POLICY_CONSENT", channel });
  if (channel === "web") return transition(state, { authRuntime });
  return transition(
    inactiveState(
      state.principalEpoch,
      nextSafeInteger(state.detailGeneration, "detailGeneration"),
      nextSafeInteger(
        state.openerAttemptGeneration,
        "openerAttemptGeneration",
      ),
      state.noticeGeneration,
    ),
    { authRuntime },
  );
}

export function completeSavedPlaceCardDetailAutomaticAuth(
  state: SavedPlaceCardDetailClientState,
  fence: SavedPlaceCardDetailAuthOperationFence,
  outcome: "SUCCEEDED" | "FAILED",
): SavedPlaceCardDetailTransition {
  if (
    !sameAuthFence(state.authOperationFence, fence) ||
    state.auth?.phase !== "AUTH_RECOVERING" ||
    state.canonicalCardId !== fence.cardId ||
    state.principalEpoch !== fence.principalEpoch
  ) {
    return transition(state);
  }
  if (outcome === "FAILED") {
    const auth = projectSavedPlaceCardDetailRecoveryFailure(state.auth);
    return transition(
      Object.freeze({
        ...state,
        phase: auth.phase,
        auth,
        authOperationFence: null,
      }),
    );
  }
  return startSavedPlaceCardDetailRequest(state, {
    cardId: fence.cardId,
    principalEpoch: fence.principalEpoch,
    cause: "AUTH_RECOVERY",
    alreadyRanAutomaticAuth: true,
  });
}

export function completeSavedPlaceCardDetailSessionConfirmation(
  state: SavedPlaceCardDetailClientState,
  fence: SavedPlaceCardDetailAuthOperationFence,
  outcome: "COMPLETED" | "FAILED" | "NOT_STARTED",
): SavedPlaceCardDetailTransition {
  if (
    !sameAuthFence(state.authOperationFence, fence) ||
    state.auth?.phase !== "AUTH_CONFIRM_SESSION" ||
    state.canonicalCardId !== fence.cardId ||
    state.principalEpoch !== fence.principalEpoch ||
    outcome !== "COMPLETED"
  ) {
    return transition(state);
  }
  const auth = projectSavedPlaceCardDetailConfirmedSession(state.auth);
  return transition(
    Object.freeze({
      ...state,
      phase: auth.phase,
      auth,
      authOperationFence: null,
    }),
  );
}

export function cleanupSavedPlaceCardDetail(
  state: SavedPlaceCardDetailClientState,
  reason: SavedPlaceCardDetailCleanupReason,
  principalEpoch: number = state.principalEpoch,
): SavedPlaceCardDetailTransition {
  assertNonnegativeSafeInteger(principalEpoch, "principalEpoch");
  const transportRuntime = abortFor(state);
  const detailGeneration = nextSafeInteger(
    state.detailGeneration,
    "detailGeneration",
  );
  const openerAttemptGeneration = nextSafeInteger(
    state.openerAttemptGeneration,
    "openerAttemptGeneration",
  );
  if (reason === "NATIVE_BACKGROUND" && state.canonicalCardId !== null) {
    return transition(
      Object.freeze({
        ...inactiveState(
          principalEpoch,
          detailGeneration,
          openerAttemptGeneration,
          state.noticeGeneration,
        ),
        canonicalCardId: state.canonicalCardId,
      }),
      { transportRuntime },
    );
  }
  return transition(
    inactiveState(
      principalEpoch,
      detailGeneration,
      openerAttemptGeneration,
      state.noticeGeneration,
    ),
    { transportRuntime },
  );
}

export function backFromSavedPlaceCardDetail(
  state: SavedPlaceCardDetailClientState,
): SavedPlaceCardDetailTransition {
  const cleaned = cleanupSavedPlaceCardDetail(state, "BACK");
  return transition(cleaned.state, {
    rootIntent: createSavedPlaceCardDetailBackIntent(),
    transportRuntime: cleaned.transportRuntime,
  });
}
