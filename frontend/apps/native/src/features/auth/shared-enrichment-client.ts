import {
  SharedEnrichmentCoordinator,
  SHARED_ENRICHMENT_LIMITS,
  type SharedEnrichmentDispatch,
  type SharedEnrichmentProjection,
  type AnySharedEnrichmentResponse as SharedEnrichmentResponse,
  type SharedEnrichmentSnapshot,
  type SharedPlaceImage,
  type SharedRefreshReceipt,
} from '@pinpop/shared';
import type { PlaceImagesProjection } from '@pinpop/shared/place-images';
import type { SharedRequestResult } from './shared-enrichment-request';
type Port = {
  query(
    ids: readonly string[],
    projection: SharedEnrichmentProjection,
    signal: AbortSignal,
  ): Promise<SharedRequestResult<SharedEnrichmentResponse>>;
  image(
    cardId: string,
    image: SharedPlaceImage,
    signal: AbortSignal,
  ): Promise<SharedRequestResult<string>>;
  refresh(
    cardId: string,
    requestId: string,
    signal: AbortSignal,
  ): Promise<SharedRequestResult<SharedRefreshReceipt>>;
};
type Asset = {
  uri?: string;
  attempts: number;
  limit: number;
  denied?: boolean;
  due: number;
  recovery?: boolean;
  flight?: AbortController;
  flightAuthority?: string;
  release?: () => void;
};
/** Exactly one instance per auth runtime. No token, raw source URL, or data URI is persisted. */
export class NativeSharedEnrichmentClient {
  readonly coordinator = new SharedEnrichmentCoordinator();
  private scope: string | null = null;
  private foreground = true;
  private timer?: ReturnType<typeof setTimeout>;
  private readonly flights = new Map<AbortController, SharedEnrichmentDispatch>();
  private readonly watchers = new Map<
    object,
    { ids: readonly string[]; projection: SharedEnrichmentProjection; stop: () => void }
  >();
  private readonly assets = new Map<string, Asset>();
  private readonly selectedImages = new Map<string, string>();
  private readonly listeners = new Set<(change?: 'confirmed-card-removal') => void>();
  private forgettingCards = false;
  private revision = 0;
  private imagesRunning = 0;
  private queryConnectionLost = false;
  private readonly awaitingFreshRead = new Set<string>();
  private readonly completedPhotoReads = new Map<string, string>();
  private readonly failedPhotoReads = new Set<string>();
  // Presentation observes the existing coordinator budget; it never schedules
  // reads or resets a generation on reopen, retry or publication changes.
  private readonly photoPollCycles = new Map<string, {
    key: string; started: number; end: number; attempts: number; scheduled: boolean;
  }>();
  private readonly completedDetailReads = new Set<string>();
  private readonly successfulDetailReads = new Map<string, string>();
  constructor(
    private readonly port: Port,
    private readonly now = () => performance.now(),
  ) {
    this.coordinator.subscribe(() => {
      this.reconcilePublishedImages();
      this.changed(this.forgettingCards ? 'confirmed-card-removal' : undefined);
    });
  }
  subscribe = (listener: (change?: 'confirmed-card-removal') => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  version = () => this.revision;
  private changed(change?: 'confirmed-card-removal') {
    this.revision++;
    for (const listener of this.listeners) listener(change);
  }
  setScope(scope: string | null) {
    if (this.scope === scope) return;
    this.scope = scope;
    this.queryConnectionLost = false;
    this.awaitingFreshRead.clear();
    this.completedPhotoReads.clear();
    this.failedPhotoReads.clear();
    this.photoPollCycles.clear();
    this.completedDetailReads.clear();
    this.successfulDetailReads.clear();
    this.selectedImages.clear();
    clearTimeout(this.timer);
    for (const [flight, dispatch] of this.flights) this.cancelQuery(flight, dispatch);
    for (const asset of this.assets.values()) this.cancelImage(asset);
    this.assets.clear();
    this.coordinator.reset();
    for (const watch of this.watchers.values())
      watch.stop = this.coordinator.watch(watch.ids, watch.projection, this.now());
    this.pump();
  }
  setForeground(active: boolean) {
    if (this.foreground === active) return;
    this.foreground = active;
    if (!active) {
      this.completedPhotoReads.clear();
      this.completedDetailReads.clear();
      this.successfulDetailReads.clear();
      for (const id of Object.keys(this.coordinator.snapshot())) this.awaitingFreshRead.add(id);
      for (const [flight, dispatch] of this.flights) this.cancelQuery(flight, dispatch);
      for (const asset of this.assets.values()) this.cancelImage(asset);
    } else this.recoverImages();
    this.coordinator.setForeground(active, this.now());
    this.pump();
  }
  watch(ids: readonly string[], projection: SharedEnrichmentProjection) {
    const key = {},
      watch = { ids, projection, stop: this.coordinator.watch(ids, projection, this.now()) };
    this.watchers.set(key, watch);
    this.pump();
    const stop = () => {
      watch.stop();
      this.watchers.delete(key);
      this.pump();
    };
    // Register the successor before retiring the old demand. React effect cleanup
    // must not cancel image downloads that the next visible window still needs.
    const update = (next: readonly string[], nextProjection: SharedEnrichmentProjection) => {
      const previous = watch.stop;
      watch.stop = this.coordinator.watch(next, nextProjection, this.now());
      watch.ids = next;
      watch.projection = nextProjection;
      previous();
      this.pump();
    };
    return Object.assign(stop, { update });
  }
  forget(ids: readonly string[]) {
    const removed = new Set(ids);
    // The screen may still be subscribed to a deleted card until its next render.
    for (const watch of this.watchers.values()) {
      const remaining = watch.ids.filter((id) => !removed.has(id));
      if (remaining.length === watch.ids.length) continue;
      const previous = watch.stop;
      watch.stop = this.coordinator.watch(remaining, watch.projection, this.now());
      watch.ids = remaining;
      previous();
    }
    // The server rejects the entire batch when one card has been deleted.
    for (const [controller, dispatch] of this.flights) {
      if (dispatch.cardIds.some((id) => removed.has(id))) this.cancelQuery(controller, dispatch);
    }
    for (const id of ids) {
      this.photoPollCycles.delete(id);
      this.completedPhotoReads.delete(id);
      this.failedPhotoReads.delete(id);
      this.completedDetailReads.delete(id);
      this.successfulDetailReads.delete(id);
    }
    for (const [key, asset] of this.assets)
      if (ids.some((id) => key.includes(`:${id}:`))) {
        this.cancelImage(asset);
        this.assets.delete(key);
      }
    const wasForgettingCards = this.forgettingCards;
    this.forgettingCards = true;
    try {
      this.coordinator.forget(ids, this.now());
    } finally {
      this.forgettingCards = wasForgettingCards;
    }
    this.pump();
  }
  private recoverImages(ids?: readonly string[]) {
    for (const [key, asset] of this.assets)
      if (!asset.uri && !asset.denied && (!ids || ids.some((id) => key.includes(`:${id}:`)))) {
        if (asset.flight) {
          asset.recovery = true;
          continue;
        }
        asset.attempts = 0;
        asset.limit = 1;
        asset.due = Math.max(asset.due, this.now());
      }
  }
  invalidate(ids: readonly string[]) {
    const snapshot = this.coordinator.snapshot();
    const places = new Set(ids.map(id => snapshot[id]?.publicPlaceId).filter(Boolean));
    const affected = new Set([...ids, ...Object.values(snapshot)
      .filter(item => places.has(item.publicPlaceId)).map(item => item.cardId)]);
    for (const id of affected) {
      this.completedPhotoReads.delete(id);
      this.failedPhotoReads.delete(id);
      this.completedDetailReads.delete(id);
      this.successfulDetailReads.delete(id);
    }
    // An explicit read recovery grants one attempt, without changing the server revision.
    this.recoverImages(ids);
    this.coordinator.invalidate(ids, this.now());
    this.pump();
  }
  snapshot(): SharedEnrichmentSnapshot {
    return this.scope === null || !this.foreground
      ? {}
      : Object.fromEntries(
          Object.entries(this.coordinator.snapshot()).filter(
            ([id]) => !this.awaitingFreshRead.has(id),
          ),
        );
  }
  selectImage = (cardId: string, imageId: string) => {
    if (this.selectedImages.get(cardId) === imageId) return;
    this.selectedImages.set(cardId, imageId);
    this.pump();
  };
  private displayCandidates(item: SharedEnrichmentSnapshot[string]) {
    return item.images.filter((image) => {
      const asset = this.assets.get(this.assetKey(item, image));
      return (
        !asset ||
        (!asset.denied && Boolean(asset.uri || asset.flight || asset.attempts < asset.limit))
      );
    });
  }
  private requestedImages(
    item: SharedEnrichmentSnapshot[string],
    projection: SharedEnrichmentProjection,
  ) {
    const candidates = this.displayCandidates(item);
    if (projection === 'SUMMARY') return [candidates[0]];
    const index = Math.max(
      0,
      candidates.findIndex((image) => image.id === this.selectedImages.get(item.cardId)),
    );
    const neighbor = index + 1 < candidates.length ? index + 1 : index - 1;
    return [candidates[index], candidates[neighbor]];
  }
  photos(
    ids: readonly string[],
    projection: SharedEnrichmentProjection = 'SUMMARY',
    retainLoadedPhotos = false,
  ): PlaceImagesProjection {
    const result: Record<string, PlaceImagesProjection[string]> = {};
    // Presentation may retain already downloaded, unlimited photos while metadata
    // revalidates. Finite assets still require the foreground fresh-read fence.
    // The coordinator remains authoritative for removal, suppression and epochs.
    const snapshot = retainLoadedPhotos && this.scope !== null && this.foreground
      ? this.coordinator.snapshot() : this.snapshot();
    for (const [id, item] of Object.entries(snapshot))
      if (ids.includes(id)) {
        const detail = projection === 'DETAIL';
        result[id] = {
          cardId: id,
          status:
            item.cacheState === 'REFRESHING' ? 'PENDING' : item.images.length ? 'READY' : 'EMPTY',
          images: this.displayCandidates(item).flatMap((image) => {
            const uri = this.assets.get(this.assetKey(item, image))?.uri;
            if (this.awaitingFreshRead.has(id) && (image.displayUntil !== null || !uri)) return [];
            return uri || detail ? [{ ...image, url: uri ?? '' }] : [];
          }),
        };
      }
    return result;
  }
  private photoReadAuthority(item: SharedEnrichmentSnapshot[string]): string {
    return JSON.stringify([item.publicPlaceId, item.incarnationId, item.generation,
      item.publicationRevision, item.cacheState, item.imageStatus, item.images.map(image => image.id)]);
  }
  private photoCycleKey(item: SharedEnrichmentSnapshot[string]): string {
    return JSON.stringify([item.publicPlaceId, item.incarnationId, item.generation]);
  }
  private updatePhotoPollCycle(id: string, now: number) {
    const cycle = this.photoPollCycles.get(id), item = this.coordinator.snapshot()[id];
    if (!cycle || !item || cycle.key !== this.photoCycleKey(item)) return;
    cycle.scheduled = item.cacheState === 'REFRESHING' &&
      cycle.attempts < SHARED_ENRICHMENT_LIMITS.dispatches &&
      now + (now - cycle.started < 20000 ? 2000 : 10000) < cycle.end;
  }
  /** Presentation only: distinguish unresolved metadata/bytes from a confirmed fallback. */
  loadingPhotoCardIds(ids: readonly string[]): readonly string[] {
    if (this.scope === null || !this.foreground) return ids;
    const snapshot = this.snapshot();
    return ids.filter((id) => {
      const item = snapshot[id];
      if (!item) return !this.failedPhotoReads.has(id);
      if (!item.images.length && this.completedPhotoReads.get(id) !== this.photoReadAuthority(item))
        return !this.failedPhotoReads.has(id);
      if (!item.images.length && (item.cacheState === 'REFRESHING' ||
          item.imageStatus === 'PENDING' || item.imageStatus === 'PROCESSING'))
        return [...this.flights.values()].some(dispatch => dispatch.cardIds.includes(id)) ||
          (item.cacheState !== 'REFRESHING' || this.photoPollCycles.get(id)?.scheduled !== false);
      const candidates = this.displayCandidates(item);
      return candidates.length > 0 && !candidates.some(image => this.assets.get(this.assetKey(item, image))?.uri);
    });
  }
  photoFallbackCardIds(ids: readonly string[]): readonly string[] {
    const snapshot = this.snapshot();
    return ids.filter(id => {
      const item = snapshot[id];
      return item && this.completedPhotoReads.get(id) === this.photoReadAuthority(item) &&
        (item.images.length === 0
          ? item.cacheState !== 'REFRESHING' && item.imageStatus !== 'PENDING' && item.imageStatus !== 'PROCESSING'
          : this.displayCandidates(item).length === 0);
    });
  }
  /** A failed request or a retained pre-invalidation cache is not a current DETAIL result. */
  hasCurrentDetail(cardId: string): boolean {
    const item = this.snapshot()[cardId];
    return Boolean(item && !this.awaitingFreshRead.has(cardId)
      && this.successfulDetailReads.get(cardId) === this.photoReadAuthority(item));
  }
  /** Display a placeholder only while the first detail read or text collection is pending. */
  informationLoading(cardId: string): boolean {
    if (this.scope === null || !this.foreground) return false;
    const item = this.snapshot()[cardId];
    if (!item) return !this.completedDetailReads.has(cardId);
    // A refresh can collect new photos/text while the previous usable graph remains visible.
    if (item.enrichment && ['READY', 'PARTIAL'].includes(item.enrichment.graph.status)) return false;
    if (['PENDING', 'PROCESSING', 'RETRY_WAIT'].includes(item.textStatus)) return true;
    // SUMMARY can arrive before the DETAIL graph, including on archive → detail navigation.
    return item.textValidity !== null && item.enrichment === undefined && !this.completedDetailReads.has(cardId);
  }
  decodedFailed = (cardId: string, imageId: string) => {
    const item = this.snapshot()[cardId],
      image = item?.images.find((value) => value.id === imageId);
    if (!item || !image) return;
    const asset = this.assets.get(this.assetKey(item, image));
    if (!asset || asset.denied) return;
    asset.uri = undefined;
    asset.denied = true;
    this.cancelImage(asset);
    this.changed();
    this.pump();
  };
  async refresh(cardId: string, requestId: string, signal: AbortSignal) {
    const scope = this.scope;
    if (scope === null) return { kind: 'transport' } as const;
    const result = await this.port.refresh(cardId, requestId, signal);
    if (scope !== this.scope || signal.aborted) return { kind: 'transport' } as const;
    if (result.kind === 'success') this.invalidate([cardId]);
    return result;
  }
  private imageAssetPrefix(item: SharedEnrichmentSnapshot[string]) {
    return [this.scope, item.cardId, item.publicPlaceId, item.incarnationId].join(':') + ':';
  }
  private assetKey(item: SharedEnrichmentSnapshot[string], image: SharedPlaceImage) {
    return this.imageAssetPrefix(item) + [item.generation, item.publicationRevision, image.id].join(':');
  }
  private imageFlightAuthority(item: SharedEnrichmentSnapshot[string], image: SharedPlaceImage) {
    return JSON.stringify([this.imageAssetPrefix(item), item.generation, image.id, image.url]);
  }
  private retainImageAsset(item: SharedEnrichmentSnapshot[string], image: SharedPlaceImage, now: number) {
    const key = this.assetKey(item, image);
    if (this.assets.has(key)) return;
    const authority = this.imageFlightAuthority(item, image);
    const prefix = this.imageAssetPrefix(item);
    let uri: string | undefined;
    for (const [oldKey, asset] of this.assets) {
      if (asset.flight && asset.flightAuthority === authority) {
        // The carried GET is the first attempt for this publication. Earlier failures stay revision-scoped.
        asset.attempts = 1;
        asset.limit = 2;
        asset.recovery = false;
        this.assets.delete(oldKey);
        this.assets.set(key, asset);
        return;
      }
      if (oldKey.startsWith(prefix) && oldKey.endsWith(':' + image.id) && asset.uri)
        uri = asset.uri;
    }
    if (uri) this.assets.set(key, { uri, attempts: 0, limit: 2, due: now });
  }
  private reconcilePublishedImages() {
    if (this.scope === null || !this.foreground || this.assets.size === 0) return;
    const now = this.now(), current = new Set<string>();
    for (const item of Object.values(this.coordinator.snapshot()))
      for (const image of item.images) {
        current.add(this.assetKey(item, image));
        this.retainImageAsset(item, image, now);
      }
    // Keep failures for a current publication, even with no screen watching it.
    for (const [key, asset] of this.assets)
      if (!current.has(key)) {
        this.cancelImage(asset);
        this.assets.delete(key);
      }
  }
  private acceptsImageResult(cardId: string, imageId: string, asset: Asset, controller: AbortController) {
    if (controller.signal.aborted || asset.flight !== controller) return false;
    this.coordinator.expire(this.now());
    const item = this.snapshot()[cardId];
    const image = item?.images.find((candidate) => candidate.id === imageId);
    if (!item || !image || asset.flightAuthority !== this.imageFlightAuthority(item, image))
      return false;
    return this.assets.get(this.assetKey(item, image)) === asset &&
      [...this.watchers.values()].some((watch) => watch.ids.includes(cardId) &&
        this.requestedImages(item, watch.projection).includes(image));
  }
  private cancelQuery(controller: AbortController, dispatch: SharedEnrichmentDispatch) {
    controller.abort();
    this.flights.delete(controller);
    // Claim/remove the old dispatch without creating a new polling cycle.
    this.coordinator.fail(dispatch, this.now());
    for (const id of dispatch.cardIds) this.updatePhotoPollCycle(id, this.now());
  }
  private cancelImage(asset: Asset) {
    asset.flight?.abort();
    asset.release?.();
  }
  private pump = () => {
    clearTimeout(this.timer);
    if (this.scope === null || !this.foreground) return;
    const now = this.now();
    const watched = new Set([...this.watchers.values()].flatMap((watch) => [...watch.ids]));
    for (const [controller, dispatch] of this.flights)
      if (!dispatch.cardIds.some((id) => watched.has(id))) this.cancelQuery(controller, dispatch);
    while (this.flights.size < 2) {
      const dispatch = this.coordinator.take(now);
      if (dispatch === null) break;
      const controller = new AbortController();
      this.flights.set(controller, dispatch);
      if (dispatch.projection === 'DETAIL') {
        for (const id of dispatch.cardIds) this.successfulDetailReads.delete(id);
        this.changed();
      }
      for (const id of dispatch.cardIds) {
        const cycle = this.photoPollCycles.get(id), item = this.coordinator.snapshot()[id];
        if (cycle && item?.cacheState === 'REFRESHING' && cycle.key === this.photoCycleKey(item))
          cycle.attempts++;
      }
      void this.port
        .query(dispatch.cardIds, dispatch.projection, controller.signal)
        .then(
          (result) => {
            if (controller.signal.aborted) return;
            if (result.kind === 'success') {
              if (this.coordinator.settle(dispatch, result.value, this.now())) {
                if (this.queryConnectionLost) {
                  this.queryConnectionLost = false;
                  this.recoverImages();
                }
                for (const id of dispatch.cardIds)
                  if (this.coordinator.accepted(dispatch, id)) {
                    this.awaitingFreshRead.delete(id);
                    const accepted = result.value.items.find(item => item.cardId === id);
                    if (accepted) {
                      this.completedPhotoReads.set(id, this.photoReadAuthority(accepted));
                      const key = this.photoCycleKey(accepted);
                      if (accepted.cacheState === 'REFRESHING' && this.photoPollCycles.get(id)?.key !== key)
                        this.photoPollCycles.set(id, {key, started: dispatch.startedAt, attempts: 1,
                          end: Math.min(dispatch.startedAt + SHARED_ENRICHMENT_LIMITS.cycleMs,
                            dispatch.startedAt + Math.max(0, Date.parse(accepted.processingDeadline!) + 30000 - Date.parse(result.value.evaluatedAt))),
                          scheduled: true});
                    }
                    this.failedPhotoReads.delete(id);
                    if (dispatch.projection === 'DETAIL') {
                      this.completedDetailReads.add(id);
                      if (accepted) this.successfulDetailReads.set(id, this.photoReadAuthority(accepted));
                    }
                  }
                this.changed();
              }
            } else {
              for (const id of dispatch.cardIds) this.failedPhotoReads.add(id);
              if (result.kind === 'transport') this.queryConnectionLost = true;
              this.coordinator.fail(
                dispatch,
                this.now(),
                result.kind === 'problem' && [401, 403, 404, 410].includes(result.problem.status)
                  ? 'authority'
                  : 'transient',
                result.kind === 'problem' ? result.retryAfterMs : undefined,
              );
            }
          },
          () => {
            if (!controller.signal.aborted) {
              for (const id of dispatch.cardIds) this.failedPhotoReads.add(id);
              this.coordinator.fail(dispatch, this.now());
            }
          },
        )
        .finally(() => {
          this.flights.delete(controller);
          for (const id of dispatch.cardIds) this.updatePhotoPollCycle(id, this.now());
          if (!controller.signal.aborted) {
            if (dispatch.projection === 'DETAIL')
              for (const id of dispatch.cardIds) this.completedDetailReads.add(id);
            this.changed();
          }
          this.pump();
        });
    }
    let next = this.coordinator.delay(now);
    const snapshot = this.snapshot();
    const visible = new Map<string, SharedEnrichmentProjection>();
    for (const watch of this.watchers.values())
      for (const id of watch.ids)
        if (visible.get(id) !== 'DETAIL') visible.set(id, watch.projection);
    // Cached bytes/failure budgets survive a closed route; network demand does not.
    const demanded = new Set<string>();
    for (const watch of this.watchers.values())
      for (const id of watch.ids) {
        const item = snapshot[id];
        if (!item) continue;
        for (const image of this.requestedImages(item, watch.projection))
          if (image) demanded.add(this.assetKey(item, image));
      }
    for (const [key, asset] of this.assets)
      if (asset.flight && !demanded.has(key)) this.cancelImage(asset);
    for (const [id, projection] of visible) {
      const item = snapshot[id];
      if (!item) continue;
      let thumbnailReady = false;
      for (const image of item.images) {
        const key = this.assetKey(item, image);
        if (!demanded.has(key)) continue;
        if (projection === 'SUMMARY' && thumbnailReady) continue;
        let asset = this.assets.get(key);
        if (!asset) {
          asset = { attempts: 0, limit: 2, due: now };
          this.assets.set(key, asset);
        }
        if (asset.uri) {
          thumbnailReady = true;
          continue;
        }
        if (asset.flight) {
          if (projection === 'SUMMARY') break;
          continue;
        }
        if (asset.denied || asset.attempts >= asset.limit) continue;
        if (asset.due > now) {
          next = Math.min(next ?? Infinity, asset.due - now);
          continue;
        }
        if (this.imagesRunning >= 2) continue;
        const controller = new AbortController(), record = asset;
        record.flight = controller;
        record.flightAuthority = this.imageFlightAuthority(item, image);
        record.attempts++;
        this.imagesRunning++;
        let released = false;
        const release = () => {
          if (released) return;
          released = true;
          this.imagesRunning--;
          if (record.flight === controller) {
            record.flight = undefined;
            record.flightAuthority = undefined;
            record.release = undefined;
          }
        };
        record.release = release;
        void this.port
          .image(id, image, controller.signal)
          .then((result) => {
            if (!this.acceptsImageResult(id, image.id, record, controller)) return;
            if (result.kind === 'transport') this.queryConnectionLost = true;
            if (result.kind === 'success') record.uri = result.value;
            else if (
              result.kind === 'problem' &&
              [401, 403, 404, 410].includes(result.problem.status)
            ) {
              record.denied = true;
              this.invalidate([id]);
            }
            record.due =
              this.now() +
              Math.max(2000, result.kind === 'problem' ? (result.retryAfterMs ?? 0) : 0);
          })
          .catch(() => {
            if (this.acceptsImageResult(id, image.id, record, controller))
              record.due = this.now() + 10000;
          })
          .finally(() => {
            release();
            if (!controller.signal.aborted && record.recovery) {
              record.recovery = false;
              record.attempts = 0;
              record.limit = 1;
              record.due = Math.max(record.due, this.now());
            }
            this.changed();
            this.pump();
          });
        // Fetch each thumbnail in order, moving to the next only after the current attempt fails.
        if (projection === 'SUMMARY') break;
      }
    }
    if (next !== null) this.timer = setTimeout(this.pump, Math.max(1, next));
  };
}
