import {
  SavedPlaceMapPreviewContractViolation,
  buildSavedPlaceMapPreviewRequest,
  validateSavedPlaceMapPreviewResponse,
  buildSavedPlaceMapPreviewV2Request,
  validateSavedPlaceMapPreviewV2Response,
} from "./contract";
import {
  buildSavedPlaceMapPreviewCollection,
  buildSavedPlaceMapPreviewV2Collection,
} from "./projection";
import {
  SAVED_PLACE_MAP_PREVIEW_FAILURE_REASONS,
  SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS,
  type SavedPlaceMapPreviewCleanupReason,
  type SavedPlaceMapPreviewCollection,
  type SavedPlaceMapPreviewController,
  type SavedPlaceMapPreviewDeadlineResult,
  type SavedPlaceMapPreviewDeadlineScheduler,
  type SavedPlaceMapPreviewDispatch,
  type SavedPlaceMapPreviewFailureReason,
  type SavedPlaceMapPreviewItem,
  type SavedPlaceMapPreviewPhase,
  type SavedPlaceMapPreviewRequestFence,
  type SavedPlaceMapPreviewResponse,
  type SavedPlaceMapPreviewSnapshot,
  type SavedPlaceMapPreviewTransition,
  type SavedPlaceMapPreviewTraversalCause,
  type SavedPlaceMapPreviewRequest,
  type SavedPlaceMapPreviewV2Collection,
  type SavedPlaceMapPreviewV2Controller,
  type SavedPlaceMapPreviewV2Item,
  type SavedPlaceMapPreviewV2Response,
} from "./types";

const assertPrincipalEpoch = (value: number): void => {
  if (!Number.isSafeInteger(value) || value < 0) {
    throw new SavedPlaceMapPreviewContractViolation(
      "principalEpoch must be a non-negative safe integer",
    );
  }
};

const nextGeneration = (value: number): number => {
  if (!Number.isSafeInteger(value) || value >= Number.MAX_SAFE_INTEGER) {
    throw new SavedPlaceMapPreviewContractViolation(
      "traversalGeneration exceeded the safe integer range",
    );
  }
  return value + 1;
};

const sameFence = (
  left: SavedPlaceMapPreviewRequestFence,
  right: SavedPlaceMapPreviewRequestFence,
): boolean =>
  left.principalEpoch === right.principalEpoch &&
  left.traversalGeneration === right.traversalGeneration &&
  left.pageIndex === right.pageIndex &&
  left.cursor === right.cursor;

type TraversalSnapshot<Collection extends SavedPlaceMapPreviewCollection> =
  Omit<SavedPlaceMapPreviewSnapshot, "collection"> &
  Readonly<{ collection: Collection | null }>;
type TraversalTransition<Collection extends SavedPlaceMapPreviewCollection> =
  Omit<SavedPlaceMapPreviewTransition, "snapshot"> &
  Readonly<{ snapshot: TraversalSnapshot<Collection> }>;
interface TraversalController<Response, Collection extends SavedPlaceMapPreviewCollection> {
  readonly snapshot: () => TraversalSnapshot<Collection>;
  readonly start: (...args: Parameters<SavedPlaceMapPreviewController["start"]>) => TraversalTransition<Collection>;
  readonly retry: (...args: Parameters<SavedPlaceMapPreviewController["retry"]>) => TraversalTransition<Collection>;
  readonly completePage: (fence: SavedPlaceMapPreviewRequestFence, response: Response, principalEpoch: number | null) => TraversalTransition<Collection>;
  readonly failPage: (...args: Parameters<SavedPlaceMapPreviewController["failPage"]>) => TraversalTransition<Collection>;
  readonly clear: (...args: Parameters<SavedPlaceMapPreviewController["clear"]>) => TraversalTransition<Collection>;
}

// Both wire versions share exactly the same traversal, cancellation and atomic publication.
const createTraversalController = <
  Item extends SavedPlaceMapPreviewItem,
  Response extends Readonly<{ items: readonly Item[]; page: SavedPlaceMapPreviewResponse["page"] }>,
  Collection extends SavedPlaceMapPreviewCollection,
>(contract: Readonly<{
  request: (cursor: string | null) => SavedPlaceMapPreviewRequest;
  validate: (response: unknown) => Response;
  project: (items: readonly Item[]) => Collection;
}>): TraversalController<Response, Collection> => {
  let phase: SavedPlaceMapPreviewPhase = "NO_SESSION";
  let principalEpoch: number | null = null;
  let traversalGeneration = 0;
  let activeDispatch: SavedPlaceMapPreviewDispatch | null = null;
  let collection: Collection | null = null;
  let failureReason: SavedPlaceMapPreviewFailureReason | null = null;
  let staging: Item[] = [];
  let stagedCardIds = new Set<string>();
  let traversedCursors = new Set<string>();

  const snapshot = (): TraversalSnapshot<Collection> => Object.freeze({
    phase,
    principalEpoch,
    traversalGeneration,
    activeRequest: activeDispatch?.fence ?? null,
    collection,
    failureReason,
    canRetry: phase === "ERROR",
  });

  const transition = (
    dispatch: SavedPlaceMapPreviewDispatch | null = null,
    abort: SavedPlaceMapPreviewRequestFence | null = null,
  ): TraversalTransition<Collection> => Object.freeze({
    snapshot: snapshot(),
    dispatch,
    abort,
  });

  const resetStaging = (): void => {
    staging = [];
    stagedCardIds = new Set<string>();
    traversedCursors = new Set<string>();
  };

  const dispatchFor = (
    cause: SavedPlaceMapPreviewTraversalCause,
    cursor: string | null,
    pageIndex: number,
  ): SavedPlaceMapPreviewDispatch => {
    if (principalEpoch === null) {
      throw new SavedPlaceMapPreviewContractViolation(
        "an authenticated principal is required for dispatch",
      );
    }
    const fence = Object.freeze({
      principalEpoch,
      traversalGeneration,
      pageIndex,
      cursor,
    });
    return Object.freeze({
      cause,
      fence,
      request: contract.request(cursor),
    });
  };

  const begin = (
    nextPrincipalEpoch: number,
    cause: SavedPlaceMapPreviewTraversalCause,
  ): TraversalTransition<Collection> => {
    assertPrincipalEpoch(nextPrincipalEpoch);
    if (
      (cause === "initial-mount" &&
        principalEpoch === nextPrincipalEpoch &&
        phase !== "NO_SESSION") ||
      (cause === "native-foreground" &&
        principalEpoch === nextPrincipalEpoch &&
        phase === "LOADING")
    ) {
      return transition();
    }
    const abort = activeDispatch?.fence ?? null;
    traversalGeneration = nextGeneration(traversalGeneration);
    principalEpoch = nextPrincipalEpoch;
    phase = "LOADING";
    collection = null;
    failureReason = null;
    resetStaging();
    activeDispatch = dispatchFor(cause, null, 0);
    return transition(activeDispatch, abort);
  };

  const toError = (
    reason: SavedPlaceMapPreviewFailureReason,
  ): TraversalTransition<Collection> => {
    phase = "ERROR";
    collection = null;
    failureReason = reason;
    activeDispatch = null;
    resetStaging();
    return transition();
  };

  const isCurrentCompletion = (
    fence: SavedPlaceMapPreviewRequestFence,
    currentPrincipalEpoch: number | null,
  ): boolean =>
    activeDispatch !== null &&
    principalEpoch !== null &&
    currentPrincipalEpoch === principalEpoch &&
    sameFence(activeDispatch.fence, fence);

  const start: TraversalController<Response, Collection>["start"] = (
    nextPrincipalEpoch,
    cause = "initial-mount",
  ) => {
    if (
      cause !== "initial-mount" &&
      cause !== "explicit-refresh" &&
      cause !== "native-foreground"
    ) {
      throw new SavedPlaceMapPreviewContractViolation(
        "traversal cause is outside the closed contract",
      );
    }
    return begin(nextPrincipalEpoch, cause);
  };

  const retry: TraversalController<Response, Collection>["retry"] = (
    currentPrincipalEpoch,
  ) => {
    assertPrincipalEpoch(currentPrincipalEpoch);
    if (
      phase !== "ERROR" ||
      principalEpoch === null ||
      principalEpoch !== currentPrincipalEpoch
    ) {
      return transition();
    }
    return begin(currentPrincipalEpoch, "error-retry");
  };

  const completePage: TraversalController<Response, Collection>["completePage"] = (
    fence,
    response,
    currentPrincipalEpoch,
  ) => {
    if (!isCurrentCompletion(fence, currentPrincipalEpoch)) {
      return transition();
    }
    let validated: Response;
    try {
      validated = contract.validate(response);
    } catch {
      return toError("INVALID_RESPONSE");
    }

    for (const item of validated.items) {
      if (stagedCardIds.has(item.cardId)) return toError("INVARIANT");
      stagedCardIds.add(item.cardId);
      staging.push(item);
    }

    const nextCursor = validated.page.nextCursor;
    if (nextCursor === null) {
      try {
        collection = contract.project(staging);
      } catch {
        return toError("INVARIANT");
      }
      phase = staging.length === 0 ? "EMPTY" : "READY";
      failureReason = null;
      activeDispatch = null;
      resetStaging();
      return transition();
    }

    if (traversedCursors.has(nextCursor)) return toError("INVARIANT");
    traversedCursors.add(nextCursor);
    if (fence.pageIndex >= Number.MAX_SAFE_INTEGER) return toError("INVARIANT");
    const cause = activeDispatch?.cause;
    if (cause === undefined) return toError("INVARIANT");
    activeDispatch = dispatchFor(cause, nextCursor, fence.pageIndex + 1);
    return transition(activeDispatch);
  };

  const failPage: TraversalController<Response, Collection>["failPage"] = (
    fence,
    reason,
    currentPrincipalEpoch,
  ) => {
    if (!isCurrentCompletion(fence, currentPrincipalEpoch)) {
      return transition();
    }
    if (!SAVED_PLACE_MAP_PREVIEW_FAILURE_REASONS.includes(reason)) {
      return toError("INVARIANT");
    }
    return toError(reason);
  };

  const clear: TraversalController<Response, Collection>["clear"] = (
    reason: SavedPlaceMapPreviewCleanupReason,
  ) => {
    if (
      reason !== "logout" &&
      reason !== "principal-change" &&
      reason !== "unmount" &&
      reason !== "native-background"
    ) {
      throw new SavedPlaceMapPreviewContractViolation(
        "cleanup reason is outside the closed contract",
      );
    }
    const abort = activeDispatch?.fence ?? null;
    traversalGeneration = nextGeneration(traversalGeneration);
    phase = "NO_SESSION";
    principalEpoch = null;
    activeDispatch = null;
    collection = null;
    failureReason = null;
    resetStaging();
    return transition(null, abort);
  };

  return Object.freeze({
    snapshot,
    start,
    retry,
    completePage,
    failPage,
    clear,
  });
};

export const createSavedPlaceMapPreviewController = (): SavedPlaceMapPreviewController =>
  createTraversalController<SavedPlaceMapPreviewItem, SavedPlaceMapPreviewResponse, SavedPlaceMapPreviewCollection>({
    request: buildSavedPlaceMapPreviewRequest,
    validate: validateSavedPlaceMapPreviewResponse,
    project: buildSavedPlaceMapPreviewCollection,
  });

export const createSavedPlaceMapPreviewV2Controller = (
  includeUserConfirmed = false,
): SavedPlaceMapPreviewV2Controller => {
  // Validate the fixed collection mode even before the first traversal.
  buildSavedPlaceMapPreviewV2Request(null, includeUserConfirmed);
  return createTraversalController<SavedPlaceMapPreviewV2Item, SavedPlaceMapPreviewV2Response, SavedPlaceMapPreviewV2Collection>({
    request: (cursor) => buildSavedPlaceMapPreviewV2Request(cursor, includeUserConfirmed),
    validate: validateSavedPlaceMapPreviewV2Response,
    project: buildSavedPlaceMapPreviewV2Collection,
  });
};

type TimerRuntime = Readonly<{
  setTimeout: (callback: () => void, delayMs: number) => unknown;
  clearTimeout: (handle: unknown) => void;
  performance?: Readonly<{ now: () => number }>;
}>;

const defaultDeadlineScheduler = (): SavedPlaceMapPreviewDeadlineScheduler => {
  const runtime = globalThis as unknown as Partial<TimerRuntime>;
  if (
    typeof runtime.setTimeout !== "function" ||
    typeof runtime.clearTimeout !== "function"
  ) {
    throw new SavedPlaceMapPreviewContractViolation(
      "the runtime does not provide a deadline scheduler",
    );
  }
  return Object.freeze({
    now: () => runtime.performance?.now() ?? Date.now(),
    schedule: (callback: () => void, delayMs: number) =>
      runtime.setTimeout?.(callback, delayMs),
    cancel: (handle: unknown) => runtime.clearTimeout?.(handle),
  });
};

export async function settleSavedPlaceMapPreviewWithinDeadline<T>(
  operation: () => Promise<T>,
  abort: () => void,
  scheduler: SavedPlaceMapPreviewDeadlineScheduler = defaultDeadlineScheduler(),
): Promise<SavedPlaceMapPreviewDeadlineResult<T>> {
  const startedAt = scheduler.now();
  let deadlineAbortRequested = false;
  const deadlineResult = (): SavedPlaceMapPreviewDeadlineResult<T> => {
    if (!deadlineAbortRequested) {
      deadlineAbortRequested = true;
      try {
        abort();
      } catch {
        // Abort is best effort; the deadline outcome must still settle first.
      }
    }
    return Object.freeze({ kind: "DEADLINE" });
  };
  const deadlineReached = (): boolean =>
    scheduler.now() - startedAt >= SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS;
  let timerHandle: unknown;
  const deadline = new Promise<SavedPlaceMapPreviewDeadlineResult<T>>(
    (resolve) => {
      timerHandle = scheduler.schedule(
        () => resolve(deadlineResult()),
        SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS,
      );
    },
  );
  const completion = Promise.resolve()
    .then(operation)
    .then<
      SavedPlaceMapPreviewDeadlineResult<T>,
    SavedPlaceMapPreviewDeadlineResult<T>
    >(
      (value) => deadlineReached()
        ? deadlineResult()
        : Object.freeze({ kind: "SUCCESS", value }),
      () => deadlineReached()
        ? deadlineResult()
        : Object.freeze({ kind: "FAILED" }),
    );
  const result = await Promise.race([completion, deadline]);
  scheduler.cancel(timerHandle);
  return result;
}
