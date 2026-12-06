import type { SavedPlaceLibraryFavoriteResponse } from '@pinpop/shared/saved-place-library-ux';
import type { SavedPlaceLibraryRequestResult } from '../auth';
import type { SavedPlaceVisitStateRequestResult } from '../auth';

export type FavoritePresentation =
  | { readonly phase: 'loading' }
  | {
      readonly phase: 'failed';
      readonly action: 'retry-read';
      readonly value: boolean | null;
    }
  | { readonly phase: 'saving' | 'unknown'; readonly value: boolean }
  | { readonly phase: 'ready'; readonly value: boolean; readonly revision: number };
export type VisitPresentation =
  { readonly phase: 'loading' | 'failed' } | { readonly phase: 'ready'; readonly value: number };
interface Attempt {
  readonly revision: number;
  readonly current: boolean;
  readonly desired: boolean;
  readonly key: string;
}
export interface NativeDetailActionsPort {
  readonly readFavorite: (
    cardId: string,
    signal: AbortSignal,
  ) => Promise<SavedPlaceLibraryRequestResult<SavedPlaceLibraryFavoriteResponse>>;
  readonly writeFavorite: (
    cardId: string,
    revision: number,
    favorite: boolean,
    key: string,
    signal: AbortSignal,
  ) => Promise<SavedPlaceLibraryRequestResult<SavedPlaceLibraryFavoriteResponse>>;
  readonly readVisit: (
    cardId: string,
    signal: AbortSignal,
  ) => Promise<SavedPlaceVisitStateRequestResult>;
  readonly currentPrincipalEpoch: () => number;
  readonly newIdempotencyKey: () => Promise<string>;
  readonly onFavoriteChanged?: () => void;
}
/** One instance per expanded detail session, retained while the sheet is collapsed. */
export class NativeDetailActionsController {
  private state: Readonly<{ favorite: FavoritePresentation; visit: VisitPresentation }> = {
    favorite: { phase: 'loading' },
    visit: { phase: 'loading' },
  };
  private readonly listeners = new Set<() => void>();
  private favoriteRequest: AbortController | null = null;
  private visitRequest: AbortController | null = null;
  private frozen: Attempt | null = null;
  private keyGeneration = 0;
  private creatingAttempt = false;
  private favoriteReconciliationReported = false;
  private started = false;
  private disposed = false;
  constructor(
    private readonly cardId: string,
    private epoch: number,
    private port: NativeDetailActionsPort,
  ) {}
  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  updatePort(port: NativeDetailActionsPort) {
    this.port = port;
  }
  rebindPrincipalEpoch(nextEpoch: number) {
    if (this.disposed || nextEpoch === this.epoch) return;
    this.pause();
    this.epoch = nextEpoch;
  }
  private current(abort?: AbortController) {
    return (
      !this.disposed && !abort?.signal.aborted && this.port.currentPrincipalEpoch() === this.epoch
    );
  }
  private publish(patch: Partial<typeof this.state>) {
    this.state = { ...this.state, ...patch };
    this.listeners.forEach((listener) => listener());
  }
  start() {
    if (this.started || !this.current()) return;
    this.started = true;
    this.retryFavorite();
    this.retryVisit();
  }
  retryFavorite = () => {
    if (
      !this.current() ||
      this.creatingAttempt ||
      this.state.favorite.phase === 'saving' ||
      this.state.favorite.phase === 'unknown'
    )
      return;
    this.favoriteRequest?.abort();
    const abort = new AbortController();
    this.favoriteRequest = abort;
    this.publish({ favorite: { phase: 'loading' } });
    void this.readFavorite(abort);
  };
  private async readFavorite(abort: AbortController) {
    try {
      const result = await this.port.readFavorite(this.cardId, abort.signal);
      if (!this.current(abort) || this.favoriteRequest !== abort) return;
      this.publish({
        favorite:
          result.kind === 'success'
            ? { phase: 'ready', value: result.value.favorite, revision: result.value.revision }
            : { phase: 'failed', action: 'retry-read', value: null },
      });
    } catch {
      if (this.current(abort)) {
        this.publish({ favorite: { phase: 'failed', action: 'retry-read', value: null } });
      }
    }
  }
  retryVisit = () => {
    if (!this.current()) return;
    this.visitRequest?.abort();
    const abort = new AbortController();
    this.visitRequest = abort;
    this.publish({ visit: { phase: 'loading' } });
    void this.port.readVisit(this.cardId, abort.signal).then(
      (result) => {
        if (!this.current(abort) || this.visitRequest !== abort) return;
        this.publish({
          visit:
            result.kind === 'success'
              ? { phase: 'ready', value: result.value.visitCount }
              : { phase: 'failed' },
        });
      },
      () => {
        if (this.current(abort)) this.publish({ visit: { phase: 'failed' } });
      },
    );
  };
  activateFavorite = () => {
    if (!this.current() || this.creatingAttempt) return;
    const favorite = this.state.favorite;
    if (favorite.phase === 'failed') {
      this.retryFavorite();
      return;
    }
    if (favorite.phase === 'unknown') {
      if (this.frozen) void this.write(this.frozen);
      return;
    }
    if (favorite.phase !== 'ready') return;
    this.creatingAttempt = true;
    const generation = ++this.keyGeneration;
    const optimistic: FavoritePresentation = { phase: 'saving', value: !favorite.value };
    this.publish({ favorite: optimistic });
    void this.beginFavoriteAttempt(favorite, generation, optimistic);
  };
  private async beginFavoriteAttempt(
    favorite: Extract<FavoritePresentation, { readonly phase: 'ready' }>,
    generation: number,
    optimistic: FavoritePresentation,
  ) {
    let key: string;
    try {
      key = await this.port.newIdempotencyKey();
    } catch {
      if (generation === this.keyGeneration) {
        this.creatingAttempt = false;
        if (this.current()) this.publish({ favorite });
      }
      return;
    }
    if (
      generation !== this.keyGeneration ||
      !this.current() ||
      this.state.favorite !== optimistic
    ) {
      if (generation === this.keyGeneration) this.creatingAttempt = false;
      return;
    }
    this.creatingAttempt = false;
    this.favoriteReconciliationReported = false;
    this.frozen = {
      revision: favorite.revision,
      current: favorite.value,
      desired: !favorite.value,
      key,
    };
    void this.write(this.frozen, true);
  }
  private async write(attempt: Attempt, prepared = false) {
    if (!this.current() || (!prepared && this.state.favorite.phase === 'saving')) return;
    this.favoriteRequest?.abort();
    const abort = new AbortController();
    this.favoriteRequest = abort;
    this.publish({ favorite: { phase: 'saving', value: attempt.desired } });
    try {
      const result = await this.port.writeFavorite(
        this.cardId,
        attempt.revision,
        attempt.desired,
        attempt.key,
        abort.signal,
      );
      if (!this.current(abort) || this.favoriteRequest !== abort) return;
      if (result.kind === 'success') {
        this.frozen = null;
        this.publish({
          favorite: {
            phase: 'ready',
            value: result.value.favorite,
            revision: result.value.revision,
          },
        });
        this.reportFavoriteReconciliation();
      } else if (
        result.kind === 'problem' &&
        result.problem.code === 'SAVED_PLACE_LIBRARY_REVISION_CONFLICT'
      ) {
        this.frozen = null;
        this.publish({ favorite: { phase: 'loading' } });
        await this.readFavorite(abort);
      } else if (
        (result.kind === 'transport' && result.outcomeUnknown) ||
        (result.kind === 'problem' &&
          result.problem.code === 'SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE')
      ) {
        this.publish({ favorite: { phase: 'unknown', value: attempt.current } });
      } else {
        this.frozen = null;
        this.publish({
          favorite: { phase: 'failed', action: 'retry-read', value: attempt.current },
        });
      }
    } catch {
      if (this.current(abort))
        this.publish({ favorite: { phase: 'unknown', value: attempt.current } });
    }
  }
  private reportFavoriteReconciliation() {
    if (this.favoriteReconciliationReported) return;
    this.favoriteReconciliationReported = true;
    this.port.onFavoriteChanged?.();
  }
  private reportInterruptedFavoriteMutation() {
    if (
      this.state.favorite.phase === 'saving' ||
      (this.state.favorite.phase === 'unknown' && this.frozen !== null)
    ) {
      this.reportFavoriteReconciliation();
    }
  }
  pause() {
    if (this.disposed) return;
    this.reportInterruptedFavoriteMutation();
    this.keyGeneration += 1;
    this.creatingAttempt = false;
    this.favoriteRequest?.abort();
    this.visitRequest?.abort();
    this.favoriteRequest = null;
    this.visitRequest = null;
    this.frozen = null;
    this.started = false;
    this.publish({ favorite: { phase: 'loading' }, visit: { phase: 'loading' } });
  }
  dispose() {
    if (this.disposed) return;
    this.reportInterruptedFavoriteMutation();
    this.disposed = true;
    this.keyGeneration += 1;
    this.creatingAttempt = false;
    this.favoriteRequest?.abort();
    this.visitRequest?.abort();
    this.favoriteRequest = null;
    this.visitRequest = null;
    this.frozen = null;
    this.publish({ favorite: { phase: 'loading' }, visit: { phase: 'loading' } });
    this.listeners.clear();
  }
}
