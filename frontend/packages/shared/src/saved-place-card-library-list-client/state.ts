import type { SavedPlaceCardListResponse } from "../saved-place-card-query";
import { SAVED_PLACE_LIBRARY_COPY, copyForAppendPhase } from "./copy";
import { projectSavedPlaceLibraryCard } from "./presentation";
import type {
  SavedPlaceLibraryAppendState,
  SavedPlaceLibraryAuthRuntimeEffect,
  SavedPlaceLibraryCompletion,
  SavedPlaceLibraryDispatch,
  SavedPlaceLibraryFailure,
  SavedPlaceLibraryInitialState,
  SavedPlaceLibraryListState,
  SavedPlaceLibraryPublicAction,
  SavedPlaceLibraryRequestCause,
  SavedPlaceLibraryRequestFence,
  SavedPlaceLibraryRequestKind,
  SavedPlaceLibraryTransition,
  SavedPlaceLibraryTransportRuntimeEffect,
} from "./types";

const noFocus = Object.freeze({ type: "none" as const });

const transition = (
  state: SavedPlaceLibraryListState,
  dispatch: SavedPlaceLibraryDispatch | null = null,
  authRuntime: SavedPlaceLibraryAuthRuntimeEffect | null = null,
  transportRuntime: SavedPlaceLibraryTransportRuntimeEffect | null = null,
): SavedPlaceLibraryTransition =>
  Object.freeze({ state, dispatch, authRuntime, transportRuntime });

const abortEffectForState = (
  state: SavedPlaceLibraryListState,
): SavedPlaceLibraryTransportRuntimeEffect | null => {
  const fence =
    state.activeRequest?.fence ?? state.pendingTransportRetirement;
  return fence === null
    ? null
    : Object.freeze({ type: "abort-request", fence });
};

const initialState = (
  phase: SavedPlaceLibraryInitialState["phase"],
  options: {
    readonly copy?: SavedPlaceLibraryInitialState["copy"];
    readonly action?: SavedPlaceLibraryPublicAction | null;
    readonly retryNotBeforeEpochMs?: number | null;
  } = {},
): SavedPlaceLibraryInitialState =>
  Object.freeze({
    phase,
    copy:
      options.copy ??
      (phase === "loading"
        ? SAVED_PLACE_LIBRARY_COPY.initial.loading
        : phase === "loaded"
          ? SAVED_PLACE_LIBRARY_COPY.initial.loaded
          : phase === "empty"
            ? SAVED_PLACE_LIBRARY_COPY.initial.empty
            : phase === "retryable-failed"
              ? SAVED_PLACE_LIBRARY_COPY.initial.retryable
              : phase === "auth-required"
                ? SAVED_PLACE_LIBRARY_COPY.initial.login
                : SAVED_PLACE_LIBRARY_COPY.initial.terminal),
    action: options.action ?? null,
    retryNotBeforeEpochMs: options.retryNotBeforeEpochMs ?? null,
  });

const appendState = (
  phase: SavedPlaceLibraryAppendState["phase"],
  options: {
    readonly copy?: SavedPlaceLibraryAppendState["copy"];
    readonly action?: SavedPlaceLibraryPublicAction | null;
    readonly retryNotBeforeEpochMs?: number | null;
  } = {},
): SavedPlaceLibraryAppendState =>
  Object.freeze({
    phase,
    copy: options.copy ?? copyForAppendPhase(phase),
    action: options.action ?? null,
    retryNotBeforeEpochMs: options.retryNotBeforeEpochMs ?? null,
  });

const assertEpoch = (epoch: number): void => {
  if (!Number.isSafeInteger(epoch) || epoch < 0) {
    throw new Error("principalEpoch must be a non-negative safe integer");
  }
};

const canRunAt = (
  nowEpochMs: number,
  retryNotBeforeEpochMs: number | null,
): boolean =>
  Number.isFinite(nowEpochMs) &&
  nowEpochMs >= 0 &&
  (retryNotBeforeEpochMs === null || nowEpochMs >= retryNotBeforeEpochMs);

const nextRequestSequence = (current: number): number => {
  const next = current + 1;
  if (!Number.isSafeInteger(next)) {
    throw new Error("requestSequence exceeded the safe integer range");
  }
  return next;
};

const request = (
  state: SavedPlaceLibraryListState,
  kind: SavedPlaceLibraryRequestKind,
  cause: SavedPlaceLibraryRequestCause,
  cursor: string | null,
): SavedPlaceLibraryDispatch => {
  const attempt = nextRequestSequence(state.requestSequence);
  return Object.freeze({
    kind,
    cause,
    fence: Object.freeze({
      principalEpoch: state.principalEpoch,
      traversalRevision: state.traversalRevision,
      cursor,
      attempt,
    }),
    query: cursor === null ? Object.freeze({}) : Object.freeze({ cursor }),
  });
};

const withRequest = (
  state: SavedPlaceLibraryListState,
  dispatch: SavedPlaceLibraryDispatch,
): SavedPlaceLibraryListState =>
  Object.freeze({
    ...state,
    requestSequence: dispatch.fence.attempt,
    initial:
      dispatch.kind === "append" ? state.initial : initialState("loading"),
    append:
      dispatch.kind === "append" ? appendState("loading") : appendState("idle"),
    activeRequest: dispatch,
    pendingTransportRetirement: null,
    announcement:
      dispatch.kind === "append"
        ? SAVED_PLACE_LIBRARY_COPY.append.loading.body
        : SAVED_PLACE_LIBRARY_COPY.initial.loading.body,
    focusTarget: noFocus,
    sentinel: Object.freeze({
      ...state.sentinel,
      armed: false,
      exitedDuringFlight: false,
      rearmOnCompletion: false,
    }),
  });

export function createSavedPlaceLibraryList(
  principalEpoch: number,
): SavedPlaceLibraryTransition {
  assertEpoch(principalEpoch);
  const base: SavedPlaceLibraryListState = Object.freeze({
    principalEpoch,
    traversalRevision: 1,
    requestSequence: 0,
    initial: initialState("loading"),
    append: appendState("idle"),
    appendRetryOrigin: null,
    items: Object.freeze([]),
    nextCursor: null,
    sentinel: Object.freeze({
      adapter: "available",
      inside: null,
      armed: false,
      exitedDuringFlight: false,
      rearmOnCompletion: false,
    }),
    activeRequest: null,
    pendingTransportRetirement: null,
    announcement: SAVED_PLACE_LIBRARY_COPY.initial.loading.body,
    focusTarget: noFocus,
  });
  const dispatch = request(base, "initial", "initial-mount", null);
  return transition(withRequest(base, dispatch), dispatch);
}

export function reuseSavedPlaceLibraryList(
  state: SavedPlaceLibraryListState,
  principalEpoch: number,
): SavedPlaceLibraryTransition {
  assertEpoch(principalEpoch);
  if (principalEpoch === state.principalEpoch) return transition(state);
  const next = createSavedPlaceLibraryList(principalEpoch);
  return transition(
    next.state,
    next.dispatch,
    next.authRuntime,
    abortEffectForState(state),
  );
}

export function purgeSavedPlaceLibraryPrincipal(
  state: SavedPlaceLibraryListState,
  principalEpoch: number,
): SavedPlaceLibraryTransition {
  assertEpoch(principalEpoch);
  const transportRuntime = abortEffectForState(state);
  const purged = createSavedPlaceLibraryList(principalEpoch).state;
  return transition(
    Object.freeze({
      ...purged,
      activeRequest: null,
      initial: initialState("auth-required", {
        copy: SAVED_PLACE_LIBRARY_COPY.initial.login,
        action: Object.freeze({ type: "login" }),
      }),
      announcement: SAVED_PLACE_LIBRARY_COPY.initial.login.title,
    }),
    null,
    null,
    transportRuntime,
  );
}

const sameRequestFence = (
  left: SavedPlaceLibraryRequestFence,
  right: SavedPlaceLibraryRequestFence,
): boolean =>
  left.principalEpoch === right.principalEpoch &&
  left.traversalRevision === right.traversalRevision &&
  left.cursor === right.cursor &&
  left.attempt === right.attempt;

const sameFence = (
  active: SavedPlaceLibraryDispatch | null,
  fence: SavedPlaceLibraryRequestFence,
): active is SavedPlaceLibraryDispatch =>
  active !== null && sameRequestFence(active.fence, fence);

const duplicateCardId = (
  existingIds: ReadonlySet<string>,
  response: SavedPlaceCardListResponse,
): boolean => {
  const observed = new Set(existingIds);
  for (const item of response.items) {
    if (observed.has(item.cardId)) return true;
    observed.add(item.cardId);
  }
  return false;
};

const refreshRequired = (
  state: SavedPlaceLibraryListState,
): SavedPlaceLibraryListState =>
  Object.freeze({
    ...state,
    activeRequest: null,
    initial: initialState(state.items.length > 0 ? "loaded" : "empty"),
    append: appendState("refresh-required", {
      action: Object.freeze({ type: "refresh-list" }),
    }),
    appendRetryOrigin: null,
    announcement: SAVED_PLACE_LIBRARY_COPY.append.refreshRequired.title,
    focusTarget: noFocus,
    sentinel: Object.freeze({ ...state.sentinel, armed: false }),
  });

export function completeSavedPlaceLibraryListSuccess(
  state: SavedPlaceLibraryListState,
  completion: SavedPlaceLibraryCompletion,
): SavedPlaceLibraryTransition {
  if (!sameFence(state.activeRequest, completion.fence))
    return transition(state);
  const active = state.activeRequest;
  const existing =
    active.kind === "append"
      ? new Set(state.items.map((item) => item.cardId))
      : new Set<string>();
  if (
    (active.kind === "append" &&
      duplicateCardId(existing, completion.response)) ||
    (active.kind === "append" &&
      completion.response.page.nextCursor === active.fence.cursor)
  ) {
    return transition(refreshRequired(state));
  }
  if (duplicateCardId(new Set<string>(), completion.response)) {
    if (active.kind === "refresh") return transition(refreshRequired(state));
    return transition(
      Object.freeze({
        ...state,
        items: Object.freeze([]),
        nextCursor: null,
        activeRequest: null,
        initial: initialState("terminal-failed"),
        append: appendState("idle"),
        sentinel: Object.freeze({ ...state.sentinel, armed: false }),
        announcement: SAVED_PLACE_LIBRARY_COPY.initial.terminal.title,
        focusTarget: noFocus,
      }),
    );
  }

  const projected = Object.freeze(
    completion.response.items.map(projectSavedPlaceLibraryCard),
  );
  if (active.kind === "append") {
    const items = Object.freeze([...state.items, ...projected]);
    const hasNext = completion.response.page.nextCursor !== null;
    const recoveredDuringFlight = state.sentinel.rearmOnCompletion;
    const completedFallbackEntry =
      active.cause === "adapter-fallback" ||
      (active.cause === "append-retry" &&
        state.appendRetryOrigin === "adapter-fallback");
    const shouldRearm =
      hasNext &&
      (state.sentinel.inside === false ||
        recoveredDuringFlight ||
        completedFallbackEntry);
    const firstCardId = projected[0]?.cardId;
    const explicitRetry = active.cause === "append-retry";
    return transition(
      Object.freeze({
        ...state,
        items,
        nextCursor: completion.response.page.nextCursor,
        activeRequest: null,
        append: appendState(hasNext ? "idle" : "end", {
          copy:
            shouldRearm && state.sentinel.adapter === "unavailable"
              ? SAVED_PLACE_LIBRARY_COPY.append.fallback
              : undefined,
          action:
            shouldRearm && state.sentinel.adapter === "unavailable"
              ? Object.freeze({ type: "load-next-page" })
              : null,
        }),
        appendRetryOrigin: null,
        sentinel: Object.freeze({
          ...state.sentinel,
          inside:
            recoveredDuringFlight || completedFallbackEntry
              ? null
              : state.sentinel.inside,
          armed: shouldRearm,
          exitedDuringFlight: false,
          rearmOnCompletion: false,
        }),
        announcement:
          projected.length === 0
            ? null
            : `장소 ${String(projected.length)}개를 더 불러왔어요.`,
        focusTarget:
          explicitRetry && firstCardId !== undefined
            ? Object.freeze({
                type: "first-appended-card",
                cardId: firstCardId,
              })
            : noFocus,
      }),
    );
  }

  const hasItems = projected.length > 0;
  const hasNext = completion.response.page.nextCursor !== null;
  return transition(
    Object.freeze({
      ...state,
      items: projected,
      nextCursor: completion.response.page.nextCursor,
      activeRequest: null,
      initial: initialState(hasItems ? "loaded" : "empty"),
      append: appendState(hasNext ? "idle" : "end", {
        copy:
          hasItems && hasNext && state.sentinel.adapter === "unavailable"
            ? SAVED_PLACE_LIBRARY_COPY.append.fallback
            : undefined,
        action:
          hasItems && hasNext && state.sentinel.adapter === "unavailable"
            ? Object.freeze({ type: "load-next-page" })
            : null,
      }),
      appendRetryOrigin: null,
      sentinel: Object.freeze({
        adapter: state.sentinel.adapter,
        inside: null,
        armed: hasItems && hasNext,
        exitedDuringFlight: false,
        rearmOnCompletion: false,
      }),
      announcement: hasItems
        ? null
        : SAVED_PLACE_LIBRARY_COPY.initial.empty.title,
      focusTarget: Object.freeze({ type: "list-heading" }),
    }),
  );
}

type ClassifiedFailure =
  | Readonly<{
      result: "retryable";
      retryNotBeforeEpochMs: number | null;
      action: "retry" | "confirm-session";
    }>
  | Readonly<{ result: "refresh-required" }>
  | Readonly<{
      result: "auth-required";
      action: "login" | "show-policy-consent";
    }>
  | Readonly<{ result: "terminal" }>
  | Readonly<{
      result: "auto-auth";
      effect: SavedPlaceLibraryAuthRuntimeEffect["projection"];
    }>;

const classifyFailure = (
  failure: SavedPlaceLibraryFailure,
): ClassifiedFailure => {
  if (failure.kind === "auth") {
    const projection = failure.projection;
    if (projection.result === "auto-auth-once") {
      return Object.freeze({ result: "auto-auth", effect: projection });
    }
    if (projection.result === "retryable") {
      return Object.freeze({
        result: "retryable",
        retryNotBeforeEpochMs: projection.retryNotBeforeEpochMs,
        action: projection.action,
      });
    }
    if (projection.result === "auth-required") {
      return Object.freeze({
        result: "auth-required",
        action: projection.action,
      });
    }
    return Object.freeze({ result: "terminal" });
  }
  if (failure.kind === "query-problem") {
    if (failure.problem.code === "PLACE_CARD_CURSOR_INVALID") {
      return Object.freeze({ result: "refresh-required" });
    }
    if (failure.problem.code === "PLACE_CARD_TEMPORARILY_UNAVAILABLE") {
      return Object.freeze({
        result: "retryable",
        retryNotBeforeEpochMs: null,
        action: "retry",
      });
    }
    return Object.freeze({ result: "terminal" });
  }
  if (["network", "timeout", "body-interrupted"].includes(failure.reason)) {
    return Object.freeze({
      result: "retryable",
      retryNotBeforeEpochMs: null,
      action: "retry",
    });
  }
  return Object.freeze({ result: "terminal" });
};

export function completeSavedPlaceLibraryListFailure(
  state: SavedPlaceLibraryListState,
  fence: SavedPlaceLibraryRequestFence,
  failure: SavedPlaceLibraryFailure,
): SavedPlaceLibraryTransition {
  if (!sameFence(state.activeRequest, fence)) return transition(state);
  const active = state.activeRequest;
  const classified = classifyFailure(failure);
  const requiresTransportRetirement =
    failure.kind === "transport" && failure.reason === "timeout";
  const transportRuntime = requiresTransportRetirement
    ? Object.freeze({
        type: "abort-request" as const,
        fence: active.fence,
      })
    : null;
  const retryableTransition = (
    nextState: SavedPlaceLibraryListState,
  ): SavedPlaceLibraryTransition =>
    transition(
      requiresTransportRetirement
        ? Object.freeze({
            ...nextState,
            pendingTransportRetirement: active.fence,
          })
        : nextState,
      null,
      null,
      transportRuntime,
    );

  if (classified.result === "auto-auth") {
    const cleared = Object.freeze({ ...state, activeRequest: null });
    return transition(
      cleared,
      null,
      Object.freeze({
        projection: classified.effect,
        replay: active,
      }),
    );
  }
  if (classified.result === "refresh-required") {
    return active.kind === "append"
      ? transition(refreshRequired(state))
      : transition(
          Object.freeze({
            ...state,
            activeRequest: null,
            initial: initialState("terminal-failed"),
            announcement: SAVED_PLACE_LIBRARY_COPY.initial.terminal.title,
          }),
        );
  }
  if (classified.result === "auth-required") {
    const policy = classified.action === "show-policy-consent";
    return transition(
      Object.freeze({
        ...state,
        items: Object.freeze([]),
        nextCursor: null,
        activeRequest: null,
        initial: initialState("auth-required", {
          copy: policy
            ? SAVED_PLACE_LIBRARY_COPY.initial.policy
            : SAVED_PLACE_LIBRARY_COPY.initial.login,
          action: Object.freeze({
            type: policy ? "show-policy-consent" : "login",
          }),
        }),
        append: appendState("idle"),
        appendRetryOrigin: null,
        sentinel: Object.freeze({ ...state.sentinel, armed: false }),
        announcement: policy
          ? SAVED_PLACE_LIBRARY_COPY.initial.policy.title
          : SAVED_PLACE_LIBRARY_COPY.initial.login.title,
        focusTarget: noFocus,
      }),
    );
  }
  if (classified.result === "terminal") {
    if (failure.kind === "auth") {
      return transition(
        Object.freeze({
          ...state,
          items: Object.freeze([]),
          nextCursor: null,
          activeRequest: null,
          initial: initialState("terminal-failed"),
          append: appendState("idle"),
          appendRetryOrigin: null,
          sentinel: Object.freeze({ ...state.sentinel, armed: false }),
          announcement: SAVED_PLACE_LIBRARY_COPY.initial.terminal.title,
          focusTarget: noFocus,
        }),
      );
    }
    if (active.kind === "append") {
      return transition(
        Object.freeze({
          ...state,
          activeRequest: null,
          nextCursor: null,
          append: appendState("terminal-failed"),
          appendRetryOrigin: null,
          sentinel: Object.freeze({ ...state.sentinel, armed: false }),
          announcement: SAVED_PLACE_LIBRARY_COPY.append.terminal.body,
          focusTarget: noFocus,
        }),
      );
    }
    return transition(
      Object.freeze({
        ...state,
        items: Object.freeze([]),
        nextCursor: null,
        activeRequest: null,
        initial: initialState("terminal-failed"),
        append: appendState("idle"),
        appendRetryOrigin: null,
        sentinel: Object.freeze({ ...state.sentinel, armed: false }),
        announcement: SAVED_PLACE_LIBRARY_COPY.initial.terminal.title,
        focusTarget: noFocus,
      }),
    );
  }

  const confirm = classified.action === "confirm-session";
  if (active.kind === "refresh") {
    return retryableTransition(
      Object.freeze({
        ...state,
        activeRequest: null,
        initial: initialState(state.items.length > 0 ? "loaded" : "empty"),
        append: appendState("refresh-required", {
          copy: confirm
            ? SAVED_PLACE_LIBRARY_COPY.initial.confirmation
            : SAVED_PLACE_LIBRARY_COPY.append.refreshRequired,
          action: Object.freeze({
            type: confirm ? "confirm-session" : "refresh-list",
          }),
          retryNotBeforeEpochMs: classified.retryNotBeforeEpochMs,
        }),
        sentinel: Object.freeze({ ...state.sentinel, armed: false }),
        announcement: confirm
          ? SAVED_PLACE_LIBRARY_COPY.initial.confirmation.title
          : SAVED_PLACE_LIBRARY_COPY.append.refreshRequired.title,
        focusTarget: noFocus,
      }),
    );
  }
  if (active.kind === "append") {
    const appendRetryOrigin =
      active.cause === "adapter-fallback" ||
      (active.cause === "append-retry" &&
        state.appendRetryOrigin === "adapter-fallback")
        ? "adapter-fallback"
        : "observer";
    return retryableTransition(
      Object.freeze({
        ...state,
        activeRequest: null,
        append: appendState("retryable-failed", {
          copy: confirm
            ? SAVED_PLACE_LIBRARY_COPY.initial.confirmation
            : SAVED_PLACE_LIBRARY_COPY.append.retryable,
          action: Object.freeze({
            type: confirm ? "confirm-session" : "retry-append",
          }),
          retryNotBeforeEpochMs: classified.retryNotBeforeEpochMs,
        }),
        appendRetryOrigin,
        sentinel: Object.freeze({ ...state.sentinel, armed: false }),
        announcement: confirm
          ? SAVED_PLACE_LIBRARY_COPY.initial.confirmation.title
          : SAVED_PLACE_LIBRARY_COPY.append.retryable.title,
        focusTarget: noFocus,
      }),
    );
  }
  return retryableTransition(
    Object.freeze({
      ...state,
      activeRequest: null,
      initial: initialState("retryable-failed", {
        copy: confirm
          ? SAVED_PLACE_LIBRARY_COPY.initial.confirmation
          : SAVED_PLACE_LIBRARY_COPY.initial.retryable,
        action: Object.freeze({
          type: confirm ? "confirm-session" : "retry-initial",
        }),
        retryNotBeforeEpochMs: classified.retryNotBeforeEpochMs,
      }),
      announcement: confirm
        ? SAVED_PLACE_LIBRARY_COPY.initial.confirmation.title
        : SAVED_PLACE_LIBRARY_COPY.initial.retryable.title,
      focusTarget: noFocus,
    }),
  );
}

export function completeSavedPlaceLibraryTransportRetirement(
  state: SavedPlaceLibraryListState,
  fence: SavedPlaceLibraryRequestFence,
): SavedPlaceLibraryTransition {
  if (
    state.pendingTransportRetirement === null ||
    !sameRequestFence(state.pendingTransportRetirement, fence)
  )
    return transition(state);
  return transition(
    Object.freeze({ ...state, pendingTransportRetirement: null }),
  );
}

export function replaySavedPlaceLibraryListAfterAuth(
  state: SavedPlaceLibraryListState,
  effect: SavedPlaceLibraryAuthRuntimeEffect,
  succeeded: boolean,
): SavedPlaceLibraryTransition {
  const replay = effect.replay;
  const isCurrent =
    replay.fence.principalEpoch === state.principalEpoch &&
    replay.fence.traversalRevision === state.traversalRevision &&
    replay.fence.attempt === state.requestSequence &&
    replay.fence.cursor ===
      (replay.kind === "append" ? state.nextCursor : null);
  if (!isCurrent || state.activeRequest !== null) return transition(state);
  if (!succeeded) {
    return transition(
      Object.freeze({
        ...state,
        requestSequence: nextRequestSequence(state.requestSequence),
        items: Object.freeze([]),
        nextCursor: null,
        pendingTransportRetirement: null,
        initial: initialState("auth-required", {
          copy: SAVED_PLACE_LIBRARY_COPY.initial.login,
          action: Object.freeze({ type: "login" }),
        }),
        append: appendState("idle"),
        appendRetryOrigin: null,
        sentinel: Object.freeze({ ...state.sentinel, armed: false }),
        announcement: SAVED_PLACE_LIBRARY_COPY.initial.login.title,
      }),
    );
  }
  const dispatch = request(
    state,
    replay.kind,
    replay.cause,
    replay.fence.cursor,
  );
  return transition(withRequest(state, dispatch), dispatch);
}

export function retrySavedPlaceLibraryInitial(
  state: SavedPlaceLibraryListState,
  nowEpochMs: number,
): SavedPlaceLibraryTransition {
  if (
    state.initial.phase !== "retryable-failed" ||
    state.initial.action?.type !== "retry-initial" ||
    !canRunAt(nowEpochMs, state.initial.retryNotBeforeEpochMs) ||
    state.activeRequest !== null ||
    state.pendingTransportRetirement !== null
  )
    return transition(state);
  const dispatch = request(state, "initial", "initial-retry", null);
  return transition(withRequest(state, dispatch), dispatch);
}

export function completeSavedPlaceLibrarySessionConfirmation(
  state: SavedPlaceLibraryListState,
): SavedPlaceLibraryTransition {
  if (state.initial.action?.type === "confirm-session") {
    return transition(
      Object.freeze({
        ...state,
        initial: initialState("retryable-failed", {
          copy: Object.freeze({
            ...SAVED_PLACE_LIBRARY_COPY.initial.confirmation,
            actionLabel: "다시 시도",
          }),
          action: Object.freeze({ type: "retry-initial" }),
        }),
      }),
    );
  }
  if (state.append.action?.type === "confirm-session") {
    const refreshConfirmation = state.append.phase === "refresh-required";
    return transition(
      Object.freeze({
        ...state,
        append: appendState(
          refreshConfirmation ? "refresh-required" : "retryable-failed",
          {
            copy: Object.freeze({
              ...SAVED_PLACE_LIBRARY_COPY.initial.confirmation,
              actionLabel: "다시 시도",
            }),
            action: Object.freeze({
              type: refreshConfirmation ? "refresh-list" : "retry-append",
            }),
          },
        ),
      }),
    );
  }
  return transition(state);
}

const startAppend = (
  state: SavedPlaceLibraryListState,
  cause: Extract<
    SavedPlaceLibraryRequestCause,
    "sentinel" | "adapter-fallback" | "append-retry"
  >,
): SavedPlaceLibraryTransition => {
  if (
    state.initial.phase !== "loaded" ||
    state.items.length === 0 ||
    state.nextCursor === null ||
    state.activeRequest !== null ||
    state.pendingTransportRetirement !== null ||
    (cause === "append-retry"
      ? state.append.phase !== "retryable-failed"
      : state.append.phase !== "idle")
  )
    return transition(state);
  const requestState =
    cause === "append-retry"
      ? state
      : Object.freeze({ ...state, appendRetryOrigin: null });
  const dispatch = request(requestState, "append", cause, state.nextCursor);
  return transition(withRequest(requestState, dispatch), dispatch);
};

export function retrySavedPlaceLibraryAppend(
  state: SavedPlaceLibraryListState,
  nowEpochMs: number,
): SavedPlaceLibraryTransition {
  if (
    state.append.action?.type !== "retry-append" ||
    !canRunAt(nowEpochMs, state.append.retryNotBeforeEpochMs)
  )
    return transition(state);
  return startAppend(state, "append-retry");
}

export function refreshSavedPlaceLibraryList(
  state: SavedPlaceLibraryListState,
  nowEpochMs: number,
): SavedPlaceLibraryTransition {
  if (
    state.append.phase !== "refresh-required" ||
    state.append.action?.type !== "refresh-list" ||
    !canRunAt(nowEpochMs, state.append.retryNotBeforeEpochMs) ||
    state.activeRequest !== null ||
    state.pendingTransportRetirement !== null
  )
    return transition(state);
  const nextRevision = state.traversalRevision + 1;
  if (!Number.isSafeInteger(nextRevision)) {
    throw new Error("traversalRevision exceeded the safe integer range");
  }
  const refreshed = Object.freeze({
    ...state,
    traversalRevision: nextRevision,
    appendRetryOrigin: null,
    sentinel: Object.freeze({ ...state.sentinel, inside: null, armed: false }),
  });
  const dispatch = request(refreshed, "refresh", "refresh", null);
  return transition(withRequest(refreshed, dispatch), dispatch);
}

export function setSavedPlaceLibrarySentinelAdapter(
  state: SavedPlaceLibraryListState,
  available: boolean,
): SavedPlaceLibraryTransition {
  const baseEligible =
    state.initial.phase === "loaded" &&
    state.items.length > 0 &&
    state.append.phase === "idle" &&
    state.nextCursor !== null &&
    state.activeRequest === null;
  const fallbackEligible = baseEligible && state.sentinel.armed;
  const recovering =
    available && state.sentinel.adapter === "unavailable";
  const recovered = recovering && baseEligible;
  const recoverOnCompletion =
    recovering && state.activeRequest?.kind === "append";
  return transition(
    Object.freeze({
      ...state,
      sentinel: Object.freeze({
        ...state.sentinel,
        adapter: available ? "available" : "unavailable",
        inside:
          recovered || recoverOnCompletion ? null : state.sentinel.inside,
        armed: recovered
          ? true
          : recoverOnCompletion
            ? false
            : state.sentinel.armed,
        exitedDuringFlight: recovered || recoverOnCompletion
          ? false
          : state.sentinel.exitedDuringFlight,
        rearmOnCompletion: recoverOnCompletion
          ? true
          : !available || recovered
            ? false
            : state.sentinel.rearmOnCompletion,
      }),
      append:
        fallbackEligible && !available
          ? appendState("idle", {
              copy: SAVED_PLACE_LIBRARY_COPY.append.fallback,
              action: Object.freeze({ type: "load-next-page" }),
            })
          : state.append.phase === "idle"
            ? appendState("idle")
            : state.append,
    }),
  );
}

export function loadNextSavedPlaceLibraryPageFallback(
  state: SavedPlaceLibraryListState,
): SavedPlaceLibraryTransition {
  if (
    state.sentinel.adapter !== "unavailable" ||
    !state.sentinel.armed ||
    state.append.action?.type !== "load-next-page"
  )
    return transition(state);
  return startAppend(state, "adapter-fallback");
}

export function observeSavedPlaceLibrarySentinel(
  state: SavedPlaceLibraryListState,
  inside: boolean,
): SavedPlaceLibraryTransition {
  if (state.sentinel.adapter !== "available") return transition(state);
  if (!inside) {
    const hasInflightAppend = state.activeRequest?.kind === "append";
    return transition(
      Object.freeze({
        ...state,
        sentinel: Object.freeze({
          ...state.sentinel,
          inside: false,
          armed: hasInflightAppend
            ? false
            : state.initial.phase === "loaded" &&
              state.items.length > 0 &&
              state.append.phase === "idle" &&
              state.nextCursor !== null,
          exitedDuringFlight: hasInflightAppend,
        }),
      }),
    );
  }

  const entered = state.sentinel.inside !== true;
  const observed = Object.freeze({
    ...state,
    sentinel: Object.freeze({ ...state.sentinel, inside: true }),
  });
  if (
    !entered ||
    !state.sentinel.armed ||
    state.initial.phase !== "loaded" ||
    state.items.length === 0 ||
    state.append.phase !== "idle" ||
    state.nextCursor === null ||
    state.activeRequest !== null
  )
    return transition(observed);
  return startAppend(observed, "sentinel");
}
