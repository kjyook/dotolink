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

export const SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY =
  'pinpop.saved-place-walking-route.disclosure-version';

export interface SavedPlaceWalkingRouteWebSnapshot {
  readonly route: SavedPlaceWalkingRouteState;
  readonly disclosureOpen: boolean;
  readonly disclosureStorageFailed: boolean;
}

interface StoragePort {
  readonly getItem: (key: string) => string | null;
  readonly setItem: (key: string, value: string) => void;
}

interface GeolocationPort {
  readonly getCurrentPosition: (
    success: PositionCallback,
    error?: PositionErrorCallback | null,
    options?: PositionOptions,
  ) => void;
}

export type SavedPlaceWalkingRouteWebRequestResult =
  | Readonly<{ kind: 'success'; response: SavedPlaceWalkingRouteResponse }>
  | Readonly<{ kind: 'feature-problem'; problem: SavedPlaceWalkingRouteProblem }>
  | Readonly<{
      kind: 'local-failure';
      reason: SavedPlaceWalkingRouteLocalFailureReason;
      retryable: boolean;
    }>
  | Readonly<{ kind: 'auth-handoff' }>;

type WalkingRouteRequester = (
  cardId: string,
  origin: SavedPlaceWalkingRoutePosition,
  signal?: AbortSignal,
) => Promise<SavedPlaceWalkingRouteWebRequestResult>;

interface SavedPlaceWalkingRouteRuntimeDependencies {
  readonly request: WalkingRouteRequester;
  readonly storage: StoragePort;
  readonly geolocation: GeolocationPort;
  readonly geolocationOptions?: PositionOptions;
  readonly now?: () => number;
  readonly maximumPositionAgeMs?: number;
  readonly maximumPositionAccuracyMeters?: number;
}

export interface SavedPlaceWalkingRouteWebRuntime {
  readonly snapshot: () => SavedPlaceWalkingRouteWebSnapshot;
  readonly subscribe: (listener: () => void) => () => void;
  readonly requestRoute: (cardId: string) => void;
  readonly confirmDisclosure: () => void;
  readonly cancelDisclosure: () => void;
  readonly retry: () => void;
  readonly clear: (reason: SavedPlaceWalkingRouteCleanupReason) => void;
  readonly destinationChanged: (cardId: string) => void;
  readonly renderFailed: (generation: number) => void;
  readonly dispose: () => void;
}

interface ActiveRequest {
  readonly generation: number;
  readonly controller: AbortController;
}

const DEFAULT_GEOLOCATION_OPTIONS: PositionOptions = Object.freeze({
  enableHighAccuracy: true,
  maximumAge: 0,
  timeout: 10_000,
});
const DEFAULT_MAXIMUM_POSITION_AGE_MS = 30_000;
const DEFAULT_MAXIMUM_POSITION_ACCURACY_METERS = 250;

function finiteNonNegative(value: number): boolean {
  return Number.isFinite(value) && value >= 0;
}

function positionMeetsPolicy(
  position: GeolocationPosition,
  now: number,
  maximumAgeMs: number,
  maximumAccuracyMeters: number,
): boolean {
  const ageMs = now - position.timestamp;
  return (
    finiteNonNegative(position.timestamp) &&
    finiteNonNegative(position.coords.accuracy) &&
    finiteNonNegative(ageMs) &&
    ageMs <= maximumAgeMs &&
    position.coords.accuracy <= maximumAccuracyMeters
  );
}

export function createSavedPlaceWalkingRouteWebRuntime(
  dependencies: SavedPlaceWalkingRouteRuntimeDependencies,
): SavedPlaceWalkingRouteWebRuntime {
  const listeners = new Set<() => void>();
  let current: SavedPlaceWalkingRouteWebSnapshot = Object.freeze({
    route: createInitialSavedPlaceWalkingRouteState(),
    disclosureOpen: false,
    disclosureStorageFailed: false,
  });
  let pendingCardId: string | null = null;
  let activeRequest: ActiveRequest | null = null;
  let disposed = false;
  const now = dependencies.now ?? Date.now;
  const maximumPositionAgeMs = dependencies.maximumPositionAgeMs ?? DEFAULT_MAXIMUM_POSITION_AGE_MS;
  const maximumPositionAccuracyMeters =
    dependencies.maximumPositionAccuracyMeters ?? DEFAULT_MAXIMUM_POSITION_ACCURACY_METERS;

  if (
    !finiteNonNegative(maximumPositionAgeMs) ||
    !finiteNonNegative(maximumPositionAccuracyMeters)
  ) {
    throw new Error('Walking-route position policy must use finite non-negative bounds');
  }

  const publish = (
    route = current.route,
    disclosureOpen = current.disclosureOpen,
    disclosureStorageFailed = current.disclosureStorageFailed,
  ): void => {
    current = Object.freeze({ route, disclosureOpen, disclosureStorageFailed });
    for (const listener of listeners) listener();
  };

  const abortRequest = (): void => {
    activeRequest?.controller.abort();
    activeRequest = null;
  };

  const localFailure = (
    generation: number,
    reason:
      | 'PERMISSION_DENIED'
      | 'POSITION_UNAVAILABLE'
      | 'POSITION_INVALID'
      | 'ACQUISITION_DEADLINE'
      | 'REQUEST_DEADLINE'
      | 'NETWORK'
      | 'INVALID_RESPONSE',
    retryable: boolean,
  ): void => {
    if (disposed || current.route.generation !== generation) return;
    activeRequest = null;
    publish(
      reduceSavedPlaceWalkingRouteState(current.route, {
        type: 'LOCAL_FAILED',
        generation,
        reason,
        retryable,
      }),
      false,
      false,
    );
  };

  const acquire = (generation: number): void => {
    try {
      dependencies.geolocation.getCurrentPosition(
        (position) => {
          if (
            disposed ||
            current.route.generation !== generation ||
            current.route.phase !== 'ACQUIRING'
          ) {
            return;
          }
          if (
            !positionMeetsPolicy(
              position,
              now(),
              maximumPositionAgeMs,
              maximumPositionAccuracyMeters,
            )
          ) {
            localFailure(generation, 'POSITION_INVALID', true);
            return;
          }
          const origin = {
            longitude: position.coords.longitude,
            latitude: position.coords.latitude,
          };
          let requesting: SavedPlaceWalkingRouteState;
          try {
            requesting = reduceSavedPlaceWalkingRouteState(current.route, {
              type: 'ORIGIN_ACCEPTED',
              generation,
              origin,
            });
          } catch {
            localFailure(generation, 'POSITION_INVALID', true);
            return;
          }
          publish(requesting, false, false);
          if (requesting.cardId === null || requesting.origin === null) {
            localFailure(generation, 'POSITION_INVALID', true);
            return;
          }
          const request: ActiveRequest = {
            generation,
            controller: new AbortController(),
          };
          activeRequest = request;
          void dependencies
            .request(requesting.cardId, requesting.origin, request.controller.signal)
            .then((result) => {
              if (
                disposed ||
                activeRequest !== request ||
                current.route.generation !== generation
              ) {
                return;
              }
              activeRequest = null;
              if (result.kind === 'success') {
                publish(
                  reduceSavedPlaceWalkingRouteState(current.route, {
                    type: 'REQUEST_SUCCEEDED',
                    generation,
                    response: result.response,
                  }),
                  false,
                  false,
                );
                return;
              }
              if (result.kind === 'feature-problem') {
                publish(
                  reduceSavedPlaceWalkingRouteState(current.route, {
                    type: 'FEATURE_PROBLEM',
                    generation,
                    problem: result.problem,
                  }),
                  false,
                  false,
                );
                return;
              }
              if (result.kind === 'auth-handoff') {
                publish(
                  reduceSavedPlaceWalkingRouteState(current.route, {
                    type: 'AUTH_HANDOFF',
                    generation,
                  }),
                  false,
                  false,
                );
                return;
              }
              localFailure(generation, result.reason, result.retryable);
            })
            .catch(() => {
              if (request.controller.signal.aborted) return;
              localFailure(generation, 'NETWORK', true);
            });
        },
        (error) => {
          if (disposed || current.route.generation !== generation) return;
          if (error.code === error.PERMISSION_DENIED) {
            localFailure(generation, 'PERMISSION_DENIED', true);
          } else if (error.code === error.TIMEOUT) {
            localFailure(generation, 'ACQUISITION_DEADLINE', true);
          } else {
            localFailure(generation, 'POSITION_UNAVAILABLE', true);
          }
        },
        dependencies.geolocationOptions ?? DEFAULT_GEOLOCATION_OPTIONS,
      );
    } catch {
      localFailure(generation, 'POSITION_UNAVAILABLE', true);
    }
  };

  const begin = (cardId: string): void => {
    abortRequest();
    let route: SavedPlaceWalkingRouteState;
    try {
      route = reduceSavedPlaceWalkingRouteState(current.route, { type: 'START', cardId });
    } catch {
      return;
    }
    pendingCardId = null;
    publish(route, false, false);
    acquire(route.generation);
  };

  const clear = (reason: SavedPlaceWalkingRouteCleanupReason): void => {
    if (disposed) return;
    abortRequest();
    pendingCardId = null;
    publish(
      reduceSavedPlaceWalkingRouteState(current.route, { type: 'CLEAR', reason }),
      false,
      false,
    );
  };

  return Object.freeze({
    snapshot: () => current,
    subscribe: (listener: () => void) => {
      if (disposed) return () => undefined;
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    requestRoute: (cardId: string) => {
      if (disposed) return;
      if (current.route.cardId !== null && current.route.cardId !== cardId) {
        clear('destination-change');
      }
      let accepted = false;
      try {
        accepted =
          dependencies.storage.getItem(SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY) ===
          SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION;
      } catch {
        accepted = false;
      }
      if (accepted) {
        begin(cardId);
        return;
      }
      pendingCardId = cardId;
      publish(current.route, true, false);
    },
    confirmDisclosure: () => {
      if (disposed || !current.disclosureOpen || pendingCardId === null) return;
      try {
        dependencies.storage.setItem(
          SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY,
          SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
        );
        if (
          dependencies.storage.getItem(SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY) !==
          SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION
        ) {
          throw new Error('Disclosure marker was not persisted');
        }
      } catch {
        publish(current.route, true, true);
        return;
      }
      begin(pendingCardId);
    },
    cancelDisclosure: () => {
      if (disposed) return;
      pendingCardId = null;
      publish(current.route, false, false);
    },
    retry: () => {
      if (disposed) return;
      abortRequest();
      const route = reduceSavedPlaceWalkingRouteState(current.route, { type: 'RETRY' });
      if (route === current.route || route.phase !== 'ACQUIRING') return;
      publish(route, false, false);
      acquire(route.generation);
    },
    clear,
    destinationChanged: (cardId: string) => {
      if (disposed) return;
      if (
        (pendingCardId !== null && pendingCardId !== cardId) ||
        (current.route.cardId !== null && current.route.cardId !== cardId)
      ) {
        clear('destination-change');
      }
    },
    renderFailed: (generation: number) => {
      if (disposed || current.route.generation !== generation) return;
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
      listeners.clear();
    },
  });
}

export function createBrowserSavedPlaceWalkingRouteWebRuntime(
  request: WalkingRouteRequester,
): SavedPlaceWalkingRouteWebRuntime {
  return createSavedPlaceWalkingRouteWebRuntime({
    request,
    storage: {
      getItem: (key) => window.localStorage.getItem(key),
      setItem: (key, value) => window.localStorage.setItem(key, value),
    },
    geolocation: {
      getCurrentPosition: (success, error, options) =>
        window.navigator.geolocation.getCurrentPosition(success, error, options),
    },
  });
}
