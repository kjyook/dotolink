import {effectivePlaceProfile} from '@pinpop/shared';
import {createNeutralMapPreviewRuntime} from './neutral-map-preview-runtime';
import type {NeutralMapPreview} from '@pinpop/shared/saved-place-map-preview';
const nativeMapSearchEnabled = () =>
  process.env.EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED === '1';
import { buildSavedPlaceMapPreviewV2Request } from '@pinpop/shared/saved-place-map-preview';
import {
  createSavedPlaceMapPreviewV2Controller,
  settleSavedPlaceMapPreviewWithinDeadline,
  type SavedPlaceMapPreviewCleanupReason,
  type SavedPlaceMapPreviewDispatch,
  type SavedPlaceMapPreviewRequest,
  type SavedPlaceMapPreviewV2Response,
  type SavedPlaceMapPreviewFailureReason,
  type SavedPlaceMapPreviewRequestFence,
  type SavedPlaceMapPreviewV2Snapshot,
  type SavedPlaceMapPreviewV2Transition,
} from '@pinpop/shared/saved-place-map-preview';
type SavedPlaceMapPreviewRequester = (
  request: SavedPlaceMapPreviewRequest,
  signal?: AbortSignal,
) => Promise<
  | Readonly<{ kind: 'success'; response: SavedPlaceMapPreviewV2Response | NeutralMapPreview }>
  | Readonly<{ kind: 'failure'; reason: SavedPlaceMapPreviewFailureReason }>
>;

export interface SavedPlaceMapPreviewRuntime {
  readonly snapshot: () => SavedPlaceMapPreviewV2Snapshot;
  readonly subscribe: (listener: () => void) => () => void;
  readonly start: (principalEpoch: number) => void;
  readonly retry: (principalEpoch: number) => void;
  readonly foreground: (principalEpoch: number) => void;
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
  if (effectivePlaceProfile(process.env.EXPO_PUBLIC_PINPOP_PLACE_PROFILE, process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED) === 'NAVER_V1') return createNeutralMapPreviewRuntime(dependencies);
  const controller = createSavedPlaceMapPreviewV2Controller(
    process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true',
  );
  const listeners = new Set<() => void>();
  let currentSnapshot = controller.snapshot();
  let activeRequest: ActiveRequest | null = null;
  let disposed = false;

  const publish = (snapshot: SavedPlaceMapPreviewV2Snapshot): void => {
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

    const signal = request.controller.signal;
    let rejectCancellation: (() => void) | undefined;
    const cancellation = new Promise<never>((_resolve, reject) => {
      rejectCancellation = () => reject(new Error('Map traversal cancelled'));
    });
    signal.addEventListener('abort', rejectCancellation!, { once: true });
    try {
      // A page budget includes Auth-owned recovery and any retry, not just each fetch.
      const settled = await settleSavedPlaceMapPreviewWithinDeadline(
        () =>
          signal.aborted
            ? cancellation
            : Promise.race([
                dependencies.request(
                  nativeMapSearchEnabled()
                    ? buildSavedPlaceMapPreviewV2Request(
                        dispatch.fence.cursor,
                        process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true',
                        true,
                      )
                    : dispatch.request,
                  signal,
                ),
                cancellation,
              ]),
        () => request.controller.abort(),
      );
      if (disposed || (signal.aborted && settled.kind !== 'DEADLINE')) return;
      const result =
        settled.kind === 'SUCCESS'
          ? settled.value
          : {
              kind: 'failure' as const,
              reason: settled.kind === 'DEADLINE' ? ('DEADLINE' as const) : ('NETWORK' as const),
            };
      if (activeRequest === request) activeRequest = null;
      const currentPrincipalEpoch = dependencies.currentAuthenticatedPrincipalEpoch();
      apply(
        result.kind === 'success' && result.response.schemaVersion !== 'saved-place-map.neutral.v2'
          ? controller.completePage(dispatch.fence, result.response, currentPrincipalEpoch)
          : controller.failPage(dispatch.fence, result.kind === 'failure' ? result.reason : 'INVALID_RESPONSE', currentPrincipalEpoch),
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
    } finally {
      signal.removeEventListener('abort', rejectCancellation!);
    }
  };

  const apply = (transition: SavedPlaceMapPreviewV2Transition): void => {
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
    foreground: (principalEpoch: number) => {
      if (!disposed) apply(controller.start(principalEpoch, 'native-foreground'));
    },
    retry: (principalEpoch: number) => {
      if (!disposed)
        apply(
          currentSnapshot.phase === 'NO_SESSION'
            ? controller.start(principalEpoch, 'explicit-refresh')
            : controller.retry(principalEpoch),
        );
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
