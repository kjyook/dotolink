import {
  createSavedPlaceMapPreviewController,
  type SavedPlaceMapPreviewCleanupReason,
  type SavedPlaceMapPreviewDispatch,
  type SavedPlaceMapPreviewRequest,
  type SavedPlaceMapPreviewResponse,
  type SavedPlaceMapPreviewFailureReason,
  type SavedPlaceMapPreviewRequestFence,
  type SavedPlaceMapPreviewSnapshot,
  type SavedPlaceMapPreviewTransition,
} from '@pinpop/shared/saved-place-map-preview';
type SavedPlaceMapPreviewRequester = (
  request: SavedPlaceMapPreviewRequest,
  signal?: AbortSignal,
) => Promise<
  | Readonly<{ kind: 'success'; response: SavedPlaceMapPreviewResponse }>
  | Readonly<{ kind: 'failure'; reason: SavedPlaceMapPreviewFailureReason }>
>;

export interface SavedPlaceMapPreviewRuntime {
  readonly snapshot: () => SavedPlaceMapPreviewSnapshot;
  readonly subscribe: (listener: () => void) => () => void;
  readonly start: (principalEpoch: number) => void;
  readonly retry: (principalEpoch: number) => void;
  readonly clear: (reason: SavedPlaceMapPreviewCleanupReason) => void;
  readonly dispose: () => void;
}

interface SavedPlaceMapPreviewRuntimeDependencies {
  readonly request: SavedPlaceMapPreviewRequester;
  readonly currentAuthenticatedPrincipalEpoch: () => number | null;
}

interface ActiveRequest {
  readonly fence: SavedPlaceMapPreviewRequestFence;
  readonly controller: AbortController;
}

function sameFence(
  left: SavedPlaceMapPreviewRequestFence,
  right: SavedPlaceMapPreviewRequestFence,
): boolean {
  return (
    left.principalEpoch === right.principalEpoch &&
    left.traversalGeneration === right.traversalGeneration &&
    left.pageIndex === right.pageIndex &&
    left.cursor === right.cursor
  );
}

export function createSavedPlaceMapPreviewRuntime(
  dependencies: SavedPlaceMapPreviewRuntimeDependencies,
): SavedPlaceMapPreviewRuntime {
  const controller = createSavedPlaceMapPreviewController();
  const listeners = new Set<() => void>();
  let currentSnapshot = controller.snapshot();
  let activeRequest: ActiveRequest | null = null;
  let disposed = false;

  const publish = (snapshot: SavedPlaceMapPreviewSnapshot): void => {
    currentSnapshot = snapshot;
    for (const listener of listeners) listener();
  };

  const abort = (fence: SavedPlaceMapPreviewRequestFence | null): void => {
    if (fence === null || activeRequest === null || !sameFence(activeRequest.fence, fence)) {
      return;
    }
    activeRequest.controller.abort();
    activeRequest = null;
  };

  const execute = async (dispatch: SavedPlaceMapPreviewDispatch): Promise<void> => {
    if (disposed) return;
    const request: ActiveRequest = {
      fence: dispatch.fence,
      controller: new AbortController(),
    };
    activeRequest = request;

    try {
      const result = await dependencies.request(dispatch.request, request.controller.signal);
      if (disposed) return;
      if (activeRequest === request) activeRequest = null;
      const currentPrincipalEpoch = dependencies.currentAuthenticatedPrincipalEpoch();
      apply(
        result.kind === 'success'
          ? controller.completePage(dispatch.fence, result.response, currentPrincipalEpoch)
          : controller.failPage(dispatch.fence, result.reason, currentPrincipalEpoch),
      );
    } catch {
      if (disposed) return;
      if (activeRequest === request) activeRequest = null;
      if (request.controller.signal.aborted) {
        return;
      }
      apply(
        controller.failPage(
          dispatch.fence,
          'NETWORK',
          dependencies.currentAuthenticatedPrincipalEpoch(),
        ),
      );
    }
  };

  const apply = (transition: SavedPlaceMapPreviewTransition): void => {
    abort(transition.abort);
    publish(transition.snapshot);
    if (transition.dispatch !== null && !disposed) void execute(transition.dispatch);
  };

  return Object.freeze({
    snapshot: () => currentSnapshot,
    subscribe: (listener: () => void) => {
      if (disposed) return () => undefined;
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    start: (principalEpoch: number) => {
      if (!disposed) apply(controller.start(principalEpoch, 'initial-mount'));
    },
    retry: (principalEpoch: number) => {
      if (!disposed) apply(controller.retry(principalEpoch));
    },
    clear: (reason: SavedPlaceMapPreviewCleanupReason) => {
      if (!disposed) apply(controller.clear(reason));
    },
    dispose: () => {
      if (disposed) return;
      apply(controller.clear('unmount'));
      disposed = true;
      listeners.clear();
    },
  });
}
