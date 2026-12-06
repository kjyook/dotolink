import {validateSavedPlaceWalkingRouteProblem} from '@pinpop/shared/saved-place-walking-route';
const importLegacyProblem = (problem: ReturnType<typeof import('@pinpop/shared/saved-place-walking-route').parseNeutralWalkingRouteProblem>) => validateSavedPlaceWalkingRouteProblem(problem, problem.status);
import type {parseNeutralWalkingRouteProblem} from '@pinpop/shared/saved-place-walking-route';
import {
  SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
  createInitialSavedPlaceWalkingRouteState,
  reduceSavedPlaceWalkingRouteState,
  type SavedPlaceWalkingRouteCleanupReason,
  type SavedPlaceWalkingRouteLocalFailureReason,
  type SavedPlaceWalkingRoutePosition,
  type SavedPlaceWalkingRouteProblem,
  type SavedPlaceWalkingRouteResponse,
  type SavedPlaceWalkingRouteState,
} from '@pinpop/shared/saved-place-walking-route';
import type {
  NativeMapWalkingRoutePermissionLease,
  NativeMapWalkingRoutePermissionPort,
} from './walking-route-permission/permission-port';

export const NATIVE_SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY =
  'pinpop.saved-place-walking-route.disclosure-version';

export interface NativeSavedPlaceWalkingRouteSnapshot {
  readonly route: SavedPlaceWalkingRouteState;
  readonly disclosureOpen: boolean;
  readonly disclosureStorageFailed: boolean;
}

export type NativeSavedPlaceWalkingRouteRequestResult =
  | Readonly<{ kind: 'success'; response: SavedPlaceWalkingRouteResponse }>
  | Readonly<{ kind: 'feature-problem'; problem: SavedPlaceWalkingRouteProblem | ReturnType<typeof parseNeutralWalkingRouteProblem> }>
  | Readonly<{
      kind: 'local-failure';
      reason: 'REQUEST_DEADLINE' | 'NETWORK' | 'INVALID_RESPONSE';
      retryable: boolean;
    }>
  | Readonly<{ kind: 'auth-handoff' }>;

export type NativeSavedPlaceWalkingRouteOriginResult =
  | Readonly<{ kind: 'success'; position: SavedPlaceWalkingRoutePosition }>
  | Readonly<{
      kind: 'failure';
      reason: Extract<
        SavedPlaceWalkingRouteLocalFailureReason,
        'PERMISSION_DENIED' | 'POSITION_UNAVAILABLE' | 'POSITION_INVALID' | 'ACQUISITION_DEADLINE'
      >;
      retryable: boolean;
    }>;

export interface NativeSavedPlaceWalkingRouteOriginPort {
  readonly acquire: (
    signal: AbortSignal,
    requestPermission?: (request: () => Promise<boolean>) => Promise<boolean>,
    isCurrent?: () => boolean,
  ) => Promise<NativeSavedPlaceWalkingRouteOriginResult>;
}

interface NativeSavedPlaceWalkingRouteStoragePort {
  readonly getItem: (key: string) => Promise<string | null>;
  readonly setItem: (key: string, value: string) => Promise<void>;
}

import type { NativeLocationUsageGate } from './location-usage-gate';

export interface NativeSavedPlaceWalkingRouteRuntimeDependencies {
  readonly locationUsage?: NativeLocationUsageGate;
  readonly storage: NativeSavedPlaceWalkingRouteStoragePort;
  readonly origin: NativeSavedPlaceWalkingRouteOriginPort;
  readonly currentPrincipalEpoch?: () => number | null;
  readonly permission?: () => NativeMapWalkingRoutePermissionPort | null;
  readonly request: (
    cardId: string,
    origin: SavedPlaceWalkingRoutePosition,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlaceWalkingRouteRequestResult>;
}

export interface NativeSavedPlaceWalkingRouteRuntime {
  readonly snapshot: () => NativeSavedPlaceWalkingRouteSnapshot;
  readonly isPermissionActionPending: () => boolean;
  readonly permissionActionEpoch: () => number;
  readonly subscribe: (listener: () => void) => () => void;
  readonly requestRoute: (cardId: string, onAccepted?: () => void) => void;
  readonly confirmDisclosure: () => void;
  readonly cancelDisclosure: () => void;
  readonly retry: () => void;
  readonly clear: (reason: SavedPlaceWalkingRouteCleanupReason) => void;
  readonly destinationChanged: (cardId: string) => void;
  readonly renderFailed: (generation: number) => void;
  readonly contextChanged: (reason?: SavedPlaceWalkingRouteCleanupReason) => void;
  readonly dispose: () => void;
}

interface ActiveOperation {
  permissionPending: boolean;
  readonly generation: number;
  readonly controller: AbortController;
  readonly lease: NativeMapWalkingRoutePermissionLease | null;
  readonly signal: AbortSignal;
  readonly removeAbortListener: () => void;
}

export function createNativeSavedPlaceWalkingRouteRuntime(
  dependencies: NativeSavedPlaceWalkingRouteRuntimeDependencies,
): NativeSavedPlaceWalkingRouteRuntime {
  const listeners = new Set<() => void>();
  let current: NativeSavedPlaceWalkingRouteSnapshot = Object.freeze({
    route: createInitialSavedPlaceWalkingRouteState(),
    disclosureOpen: false,
    disclosureStorageFailed: false,
  });
  let activeOperation: ActiveOperation | null = null;
  let permissionActionSequence = 0;
  let pendingCardId: string | null = null;
  let localOperationGeneration = 0;
  let disposed = false;
  let boundPrincipalEpoch: number | null = null;

  const publish = (
    route = current.route,
    disclosureOpen = current.disclosureOpen,
    disclosureStorageFailed = current.disclosureStorageFailed,
  ): void => {
    current = Object.freeze({ route, disclosureOpen, disclosureStorageFailed });
    listeners.forEach((listener) => listener());
  };

  const abortActive = (): void => {
    const operation = activeOperation;
    activeOperation = null;
    operation?.removeAbortListener();
    operation?.controller.abort();
    operation?.lease?.release();
  };

  const isForegroundBound = (): boolean =>
    (dependencies.locationUsage?.isEnabled() ?? true) &&
    (dependencies.currentPrincipalEpoch === undefined ||
      (boundPrincipalEpoch !== null &&
        dependencies.currentPrincipalEpoch() === boundPrincipalEpoch));

  const completeActive = (): void => {
    const operation = activeOperation;
    activeOperation = null;
    operation?.removeAbortListener();
    operation?.lease?.release();
  };

  const localFailure = (
    generation: number,
    reason: SavedPlaceWalkingRouteLocalFailureReason,
    retryable: boolean,
  ): void => {
    if (disposed || current.route.generation !== generation) return;
    if (!isForegroundBound()) return clear('principal-change');
    const route = reduceSavedPlaceWalkingRouteState(current.route, {
      type: 'LOCAL_FAILED',
      generation,
      reason,
      retryable,
    });
    completeActive();
    publish(route, false, false);
  };

  const acquireAndRequest = (generation: number): void => {
    const controller = new AbortController();
    const port = dependencies.permission?.();
    const lease = port?.begin(controller.signal) ?? null;
    if (dependencies.permission && lease === null) return clear('principal-change');
    const signal = lease?.signal ?? controller.signal;
    const abort = () => {
      if (activeOperation !== operation) return;
      if (lease?.timedOut() && isForegroundBound()) {
        localFailure(generation, 'ACQUISITION_DEADLINE', true);
      } else {
        clear('native-background');
      }
    };
    const operation: ActiveOperation = {
      permissionPending: false,
      generation,
      controller,
      lease,
      signal,
      removeAbortListener: () => signal.removeEventListener('abort', abort),
    };
    activeOperation = operation;
    signal.addEventListener('abort', abort, { once: true });
    void dependencies.origin
      .acquire(
        signal,
        async (request) => {
          operation.permissionPending = true;
          ++permissionActionSequence;
          try {
            return await (lease !== null ? lease.requestPermission(request) : request());
          } finally {
            operation.permissionPending = false;
            if (activeOperation === operation) ++permissionActionSequence;
          }
        },
        () =>
          (dependencies.locationUsage?.isEnabled() ?? true) &&
          (lease !== null ? lease.currentPrincipalEpoch() !== null : isForegroundBound()),
      )
      .then((originResult) => {
        if (
          disposed ||
          activeOperation !== operation ||
          signal.aborted ||
          current.route.generation !== generation ||
          current.route.phase !== 'ACQUIRING'
        ) {
          return;
        }
        if (lease !== null) boundPrincipalEpoch = lease.currentPrincipalEpoch();
        if (!isForegroundBound()) return clear('principal-change');
        if (originResult.kind === 'failure') {
          localFailure(generation, originResult.reason, originResult.retryable);
          return;
        }

        let requesting: SavedPlaceWalkingRouteState;
        try {
          requesting = reduceSavedPlaceWalkingRouteState(current.route, {
            type: 'ORIGIN_ACCEPTED',
            generation,
            origin: originResult.position,
          });
        } catch {
          localFailure(generation, 'POSITION_INVALID', true);
          return;
        }
        publish(requesting, false, false);
        if (activeOperation !== operation || signal.aborted || !isForegroundBound()) return;
        const cardId = requesting.cardId;
        const origin = requesting.origin;
        if (cardId === null || origin === null) {
          localFailure(generation, 'POSITION_INVALID', true);
          return;
        }

        // Keep request errors out of the origin acquisition catch below.
        // The request port normally returns typed failures, but an unexpected
        // adapter exception must never appear as a location error.
        let pendingRequest: Promise<NativeSavedPlaceWalkingRouteRequestResult>;
        try {
          pendingRequest = dependencies.request(cardId, origin, signal);
        } catch {
          localFailure(generation, 'INVALID_RESPONSE', false);
          return;
        }
        void pendingRequest
          .then((requestResult) => {
            if (
              disposed ||
              activeOperation !== operation ||
              signal.aborted ||
              current.route.generation !== generation
            ) {
              return;
            }
            if (!isForegroundBound()) return clear('principal-change');
            if (requestResult.kind === 'success') {
              const route = reduceSavedPlaceWalkingRouteState(current.route, {
                type: 'REQUEST_SUCCEEDED',
                generation,
                response: requestResult.response,
              });
              completeActive();
              publish(route, false, false);
              return;
            }
            if (requestResult.kind === 'feature-problem') {
              if (['PLACE_DATA_EPOCH_EXPIRED', 'PLACE_CAPABILITY_UNAVAILABLE', 'PLACE_CONTRACT_REQUIRED'].includes(requestResult.problem.code)) {completeActive(); clear('principal-change'); return;}
              const problem = requestResult.problem;
              if (problem.type !== 'https://pinpop.example/problems/saved-place-walking-route' || problem.code === 'PLACE_DATA_EPOCH_EXPIRED' || problem.code === 'PLACE_CAPABILITY_UNAVAILABLE' || problem.code === 'PLACE_CONTRACT_REQUIRED') return;
              const route = reduceSavedPlaceWalkingRouteState(current.route, {
                type: 'FEATURE_PROBLEM',
                generation,
                problem: importLegacyProblem(problem),
              });
              completeActive();
              publish(route, false, false);
              return;
            }
            if (requestResult.kind === 'auth-handoff') {
              const route = reduceSavedPlaceWalkingRouteState(current.route, {
                type: 'AUTH_HANDOFF',
                generation,
              });
              completeActive();
              publish(route, false, false);
              return;
            }
            localFailure(generation, requestResult.reason, requestResult.retryable);
          })
          .catch(() => {
            if (signal.aborted || activeOperation !== operation) return;
            localFailure(generation, 'INVALID_RESPONSE', false);
          });
      })
      .catch(() => {
        if (signal.aborted || activeOperation !== operation) return;
        localFailure(generation, 'POSITION_UNAVAILABLE', true);
      });
  };

  const begin = (cardId: string): void => {
    if (dependencies.currentPrincipalEpoch && !isForegroundBound())
      return clear('principal-change');
    abortActive();
    let route: SavedPlaceWalkingRouteState;
    try {
      route = reduceSavedPlaceWalkingRouteState(current.route, { type: 'START', cardId });
    } catch {
      return;
    }
    pendingCardId = null;
    publish(route, false, false);
    acquireAndRequest(route.generation);
  };

  const clear = (reason: SavedPlaceWalkingRouteCleanupReason): void => {
    if (disposed) return;
    localOperationGeneration += 1;
    abortActive();
    pendingCardId = null;
    boundPrincipalEpoch = null;
    publish(
      reduceSavedPlaceWalkingRouteState(current.route, { type: 'CLEAR', reason }),
      false,
      false,
    );
  };

  const stopUsageSubscription = dependencies.locationUsage?.subscribe(() => {
    if (!dependencies.locationUsage!.isEnabled()) clear('clear');
  });
  return Object.freeze({
    snapshot: () => current,
    isPermissionActionPending: () => activeOperation?.permissionPending ?? false,
    permissionActionEpoch: () => permissionActionSequence,
    subscribe: (listener: () => void) => {
      if (disposed) return () => undefined;
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    requestRoute: (cardId: string, onAccepted?: () => void) => {
      if (disposed) return;
      if (dependencies.locationUsage && !dependencies.locationUsage.isEnabled())
        return clear('clear');
      if (current.route.cardId !== null && current.route.cardId !== cardId) {
        clear('destination-change');
      }
      if (dependencies.currentPrincipalEpoch) {
        boundPrincipalEpoch = dependencies.currentPrincipalEpoch();
        if (boundPrincipalEpoch === null) return;
      }
      pendingCardId = cardId;
      const operationGeneration = ++localOperationGeneration;
      try { onAccepted?.(); } catch { /* Observation cannot block an admitted route request. */ }
      void dependencies.storage
        .getItem(NATIVE_SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY)
        .then((value) => {
          if (
            disposed ||
            operationGeneration !== localOperationGeneration ||
            pendingCardId !== cardId
          ) {
            return;
          }
          if (value === SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION) {
            begin(cardId);
            return;
          }
          publish(current.route, true, false);
        })
        .catch(() => {
          if (
            disposed ||
            operationGeneration !== localOperationGeneration ||
            pendingCardId !== cardId
          ) {
            return;
          }
          publish(current.route, true, true);
        });
    },
    confirmDisclosure: () => {
      if (dependencies.locationUsage && !dependencies.locationUsage.isEnabled())
        return clear('clear');
      if (disposed || !current.disclosureOpen || pendingCardId === null) return;
      const cardId = pendingCardId;
      const operationGeneration = ++localOperationGeneration;
      void dependencies.storage
        .setItem(
          NATIVE_SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY,
          SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
        )
        .then(() =>
          dependencies.storage.getItem(NATIVE_SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY),
        )
        .then((value) => {
          if (
            disposed ||
            operationGeneration !== localOperationGeneration ||
            pendingCardId !== cardId
          ) {
            return;
          }
          if (value !== SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION) {
            throw new Error('Disclosure marker was not persisted');
          }
          begin(cardId);
        })
        .catch(() => {
          if (
            disposed ||
            operationGeneration !== localOperationGeneration ||
            pendingCardId !== cardId
          ) {
            return;
          }
          publish(current.route, true, true);
        });
    },
    cancelDisclosure: () => {
      if (disposed) return;
      localOperationGeneration += 1;
      pendingCardId = null;
      publish(current.route, false, false);
    },
    retry: () => {
      if (disposed) return;
      if (!isForegroundBound()) return clear('principal-change');
      localOperationGeneration += 1;
      abortActive();
      const route = reduceSavedPlaceWalkingRouteState(current.route, { type: 'RETRY' });
      if (route === current.route || route.phase !== 'ACQUIRING') return;
      publish(route, false, false);
      acquireAndRequest(route.generation);
    },
    clear,
    contextChanged: (reason: SavedPlaceWalkingRouteCleanupReason = 'principal-change') => {
      if (disposed) return;
      if (dependencies.locationUsage && !dependencies.locationUsage.isEnabled())
        return clear('clear');
      if (dependencies.currentPrincipalEpoch === undefined) return;
      const epoch = dependencies.currentPrincipalEpoch();
      const lease = activeOperation?.lease;
      if (
        current.route.phase === 'ACQUIRING' &&
        current.route.origin === null &&
        lease?.canRetainIntent()
      )
        return;
      if (lease && epoch !== null && lease.currentPrincipalEpoch() === epoch) {
        boundPrincipalEpoch = epoch;
      }
      if (boundPrincipalEpoch !== null && epoch !== boundPrincipalEpoch) clear(reason);
    },
    destinationChanged: (cardId: string) => {
      if (disposed) return;
      if (
        (pendingCardId !== null && pendingCardId !== cardId) ||
        (current.route.cardId !== null && current.route.cardId !== cardId) ||
        (current.route.phase !== 'IDLE' && pendingCardId === null && current.route.cardId === null)
      ) {
        clear('destination-change');
      }
    },
    renderFailed: (generation: number) => {
      if (disposed || current.route.generation !== generation || current.route.phase !== 'READY') {
        return;
      }
      abortActive();
      publish(
        reduceSavedPlaceWalkingRouteState(current.route, {
          type: 'RENDER_FAILED',
          generation,
        }),
        false,
        false,
      );
    },
    dispose: () => {
      if (disposed) return;
      clear('unmount');
      disposed = true;
      stopUsageSubscription?.();
      listeners.clear();
    },
  });
}
