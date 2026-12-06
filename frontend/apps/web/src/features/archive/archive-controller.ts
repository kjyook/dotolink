import type { QueryClient } from '@tanstack/react-query';
import {
  completeSavedPlaceLibraryListFailure,
  completeSavedPlaceLibraryListSuccess,
  completeSavedPlaceLibraryTransportRetirement,
  createSavedPlaceLibraryCacheKey,
  createSavedPlaceLibraryList,
  loadNextSavedPlaceLibraryPageFallback,
  observeSavedPlaceLibrarySentinel,
  purgeSavedPlaceLibraryPrincipal,
  refreshSavedPlaceLibraryList,
  replaySavedPlaceLibraryListAfterAuth,
  retrySavedPlaceLibraryAppend,
  retrySavedPlaceLibraryInitial,
  setSavedPlaceLibrarySentinelAdapter,
  type SavedPlaceLibraryAuthProjection,
  type SavedPlaceLibraryAuthRuntimeEffect,
  type SavedPlaceLibraryDispatch,
  type SavedPlaceLibraryFailure,
  type SavedPlaceLibraryListState,
  type SavedPlaceLibraryPublicAction,
  type SavedPlaceLibraryRequestFence,
  type SavedPlaceLibraryTransition,
} from '@pinpop/shared/saved-place-card-library-list-client';
import type { SavedPlaceCardListResponse } from '@pinpop/shared/saved-place-card-query';

export type ArchiveListRequestResult =
  | Readonly<{ kind: 'success'; response: SavedPlaceCardListResponse }>
  | Readonly<{ kind: 'failure'; failure: SavedPlaceLibraryFailure }>;

export interface ArchiveListRuntimePort {
  readonly request: (
    dispatch: SavedPlaceLibraryDispatch,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
  ) => Promise<ArchiveListRequestResult>;
  readonly handleAuthProjection: (projection: SavedPlaceLibraryAuthProjection) => void;
  readonly recoverAuth: (
    effect: SavedPlaceLibraryAuthRuntimeEffect,
    expectedPrincipalEpoch: number,
  ) => Promise<boolean>;
  readonly now: () => number;
}

type Listener = () => void;

const sameFence = (
  left: SavedPlaceLibraryRequestFence,
  right: SavedPlaceLibraryRequestFence,
): boolean =>
  left.principalEpoch === right.principalEpoch &&
  left.traversalRevision === right.traversalRevision &&
  left.cursor === right.cursor &&
  left.attempt === right.attempt;

class ArchiveListController {
  private state: SavedPlaceLibraryListState;
  private readonly listeners = new Set<Listener>();
  private activeTransport: Readonly<{
    fence: SavedPlaceLibraryRequestFence;
    controller: AbortController;
  }> | null = null;
  private disposed = false;

  constructor(
    private readonly queryClient: QueryClient,
    readonly principalEpoch: number,
    private port: ArchiveListRuntimePort,
  ) {
    const initial = createSavedPlaceLibraryList(principalEpoch);
    this.state = initial.state;
    this.publish();
    this.commit(initial, false);
  }

  updatePort(port: ArchiveListRuntimePort): void {
    this.port = port;
  }

  subscribe = (listener: Listener): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  snapshot = (): SavedPlaceLibraryListState => this.state;

  dispose(): void {
    if (this.disposed) return;
    this.disposed = true;
    this.state = purgeSavedPlaceLibraryPrincipal(
      this.state,
      this.principalEpoch,
    ).state;
    this.activeTransport?.controller.abort();
    this.activeTransport = null;
    this.listeners.clear();
    this.queryClient.removeQueries({
      queryKey: createSavedPlaceLibraryCacheKey(this.principalEpoch),
      exact: true,
    });
  }

  setObserverAvailable(available: boolean): void {
    this.commit(setSavedPlaceLibrarySentinelAdapter(this.state, available), false);
  }

  observeSentinel(inside: boolean): void {
    this.commit(observeSavedPlaceLibrarySentinel(this.state, inside), false);
  }

  run(action: SavedPlaceLibraryPublicAction): void {
    const now = this.port.now();
    switch (action.type) {
      case 'retry-initial':
        this.commit(retrySavedPlaceLibraryInitial(this.state, now), false);
        return;
      case 'retry-append':
        this.commit(retrySavedPlaceLibraryAppend(this.state, now), false);
        return;
      case 'refresh-list':
        this.commit(refreshSavedPlaceLibraryList(this.state, now), false);
        return;
      case 'load-next-page':
        this.commit(loadNextSavedPlaceLibraryPageFallback(this.state), false);
        return;
      case 'confirm-session':
      case 'login':
      case 'show-policy-consent':
        return;
    }
  }

  private publish(): void {
    if (this.disposed) return;
    this.queryClient.setQueryData(
      createSavedPlaceLibraryCacheKey(this.principalEpoch),
      this.state,
    );
    for (const listener of this.listeners) listener();
  }

  private commit(
    transition: SavedPlaceLibraryTransition,
    alreadyRanAutomaticAuth: boolean,
  ): void {
    if (this.disposed) return;
    this.state = transition.state;
    const retirement = transition.transportRuntime;
    if (
      retirement !== null &&
      this.activeTransport !== null &&
      sameFence(this.activeTransport.fence, retirement.fence)
    ) {
      this.activeTransport.controller.abort();
      this.activeTransport = null;
      this.state = completeSavedPlaceLibraryTransportRetirement(
        this.state,
        retirement.fence,
      ).state;
    }
    this.publish();
    if (transition.dispatch !== null) {
      void this.execute(transition.dispatch, alreadyRanAutomaticAuth);
    }
    if (transition.authRuntime !== null) {
      void this.recover(transition.authRuntime);
    }
  }

  private async execute(
    dispatch: SavedPlaceLibraryDispatch,
    alreadyRanAutomaticAuth: boolean,
  ): Promise<void> {
    if (this.disposed) return;
    const controller = new AbortController();
    this.activeTransport = { fence: dispatch.fence, controller };
    let result: ArchiveListRequestResult;
    try {
      result = await this.port.request(
        dispatch,
        alreadyRanAutomaticAuth,
        controller.signal,
      );
    } catch {
      if (controller.signal.aborted) return;
      result = {
        kind: 'failure',
        failure: { kind: 'transport', reason: 'network' },
      };
    }
    if (this.disposed) return;
    const awaitsTransportRetirement =
      result.kind === 'failure' &&
      result.failure.kind === 'transport' &&
      result.failure.reason === 'timeout';
    if (
      !awaitsTransportRetirement &&
      this.activeTransport !== null &&
      sameFence(this.activeTransport.fence, dispatch.fence)
    ) {
      this.activeTransport = null;
    }
    if (result.kind === 'success') {
      this.commit(
        completeSavedPlaceLibraryListSuccess(this.state, {
          fence: dispatch.fence,
          response: result.response,
        }),
        alreadyRanAutomaticAuth,
      );
      return;
    }
    if (result.failure.kind === 'auth') {
      this.port.handleAuthProjection(result.failure.projection);
    }
    this.commit(
      completeSavedPlaceLibraryListFailure(
        this.state,
        dispatch.fence,
        result.failure,
      ),
      alreadyRanAutomaticAuth,
    );
  }

  private async recover(effect: SavedPlaceLibraryAuthRuntimeEffect): Promise<void> {
    const succeeded = await this.port.recoverAuth(effect, this.principalEpoch);
    if (this.disposed) return;
    this.commit(
      replaySavedPlaceLibraryListAfterAuth(this.state, effect, succeeded),
      succeeded,
    );
  }
}

const controllerStores = new WeakMap<
  QueryClient,
  Map<number, ArchiveListController>
>();

export function getArchiveListController(
  queryClient: QueryClient,
  principalEpoch: number,
  port: ArchiveListRuntimePort,
): ArchiveListController {
  let store = controllerStores.get(queryClient);
  if (store === undefined) {
    store = new Map();
    controllerStores.set(queryClient, store);
  }
  for (const [epoch, controller] of store) {
    if (epoch === principalEpoch) continue;
    controller.dispose();
    store.delete(epoch);
  }
  let controller = store.get(principalEpoch);
  if (controller === undefined) {
    controller = new ArchiveListController(queryClient, principalEpoch, port);
    store.set(principalEpoch, controller);
  } else {
    controller.updatePort(port);
  }
  return controller;
}

export function purgeArchiveListControllers(queryClient: QueryClient): void {
  const store = controllerStores.get(queryClient);
  if (store === undefined) return;
  for (const controller of store.values()) controller.dispose();
  store.clear();
}
