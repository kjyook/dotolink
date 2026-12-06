import { SharedEnrichmentQuery } from './shared-enrichment-query';
import {
  naverPublicationCurrent,
  type NaverVisibilitySnapshot,
  type NaverPublication,
  type NativePlaceImagesReadResult,
} from './naver-direct-visibility';
import { AppState } from 'react-native';
import { useOptionalNativeAuthForPlaceImages } from './auth-provider';
import { useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import {
  PlaceImagesBatchPlan,
  placeImagesDisplayConfig,
  type PlaceImagesProjection,
  type PlaceImagesReadResult,
  type PlaceImagesDispatch,
} from '@pinpop/shared/place-images';

export interface PlaceImagesClientPort {
  readonly context?: string;
  readonly currentContext?: () => string;
  readonly visibility?: NaverVisibilitySnapshot;
  readonly currentVisibility?: () => NaverVisibilitySnapshot | undefined;
  readonly ownerEpoch: number | null;
  readonly ready: boolean;
  readonly currentOwner: () => number | null;
  readonly request?: (
    cardIds: readonly string[],
    signal: AbortSignal,
  ) => Promise<NativePlaceImagesReadResult>;
}
export interface PlaceImagesRenderContext {
  readonly displayScope?: string;
  readonly displayActive?: boolean;
  readonly revisionByCardId: Readonly<Record<string, string>>;
  readonly loadingCardIds?: readonly string[];
  readonly fallbackCardIds?: readonly string[];
  readonly sourcePreviewByCardId?: Readonly<Record<string, string>>;
  readonly onSelectionChange?: (cardId: string, imageId: string) => void;
}
interface Props {
  readonly retainLoadedPhotos?: boolean;
  readonly includeSourcePreviews?: boolean;
  readonly sourcePreviewsOnly?: boolean;
  readonly sourcePreviewGeneration?: unknown;
  readonly cardIds: readonly string[];
  readonly generation: unknown;
  readonly recoveryGeneration?: number;
  readonly ownerEpoch?: number;
  readonly active?: boolean;
  readonly port?: PlaceImagesClientPort;
  readonly projection?: import('@pinpop/shared').SharedEnrichmentProjection;
  readonly children: (
    images: PlaceImagesProjection,
    onDecodeFailure?: (cardId: string, imageId: string) => void,
    context?: PlaceImagesRenderContext,
  ) => ReactNode;
}
const EMPTY: PlaceImagesProjection = Object.freeze({});

export function SavedPlaceImagesQuery(props: Props) {
  const auth = useOptionalNativeAuthForPlaceImages();
  const render = (sourcePreviewByCardId: Readonly<Record<string, string>>) => {
    const children: Props['children'] = (images, failure, context) => props.children(images, failure, {
      ...context, revisionByCardId: context?.revisionByCardId ?? {}, sourcePreviewByCardId,
    });
    if (props.sourcePreviewsOnly) return <>{children(EMPTY)}</>;
    return auth?.sharedEnrichment ? <SharedSavedPlaceImagesQuery {...props} auth={auth} children={children} />
      : <LegacySavedPlaceImagesQuery {...props} children={children} />;
  };
  return props.includeSourcePreviews && auth
    ? <NativeMapSourcePreviews auth={auth} cardIds={props.cardIds}
        generation={[props.generation, props.sourcePreviewGeneration]}
        active={props.active !== false && (props.ownerEpoch === undefined || props.ownerEpoch === auth.savedPlacePrincipalEpoch)}>
        {render}
      </NativeMapSourcePreviews>
    : render({});
}
// Map previews cannot depend on whether the archive tab has ever been opened.
// Read the existing private library contract, retaining only the requested cards.
function NativeMapSourcePreviews({auth, cardIds, generation, active = true, children}: {
  readonly auth: Pick<NonNullable<ReturnType<typeof useOptionalNativeAuthForPlaceImages>>, 'savedPlacePrincipalEpoch' |
    'savedPlaceRuntimeActive' | 'currentSavedPlacePrincipalEpoch' | 'placeProjectionContext' |
    'currentPlaceProjectionContext' | 'requestSavedPlaceLibrary' | 'currentNaverVisibility'>;
  readonly cardIds: readonly string[];
  readonly generation: unknown;
  readonly active?: boolean;
  readonly children: (urls: Readonly<Record<string, string>>) => ReactNode;
}) {
  const [foreground, setForeground] = useState(0);
  const epoch = auth.savedPlacePrincipalEpoch, context = auth.placeProjectionContext;
  const ids = JSON.stringify([...new Set(cardIds)]);
  const key = JSON.stringify([epoch, context, generation, foreground]);
  const enabled = active && auth.savedPlaceRuntimeActive && AppState.currentState === 'active';
  const latestAuth = useRef(auth);
  const latestLifecycle = useRef({enabled, key});
  useLayoutEffect(() => { latestAuth.current = auth; latestLifecycle.current = {enabled, key}; });
  const [snapshot, setSnapshot] = useState<{key: string; entries: Record<string, {
    url: string; publication?: NaverPublication;
  }>}>({key: '', entries: {}});
  const cache = useRef<{key: string; entries: Map<string, {
    url: string | null; publication?: NaverPublication;
  }>; cursor?: string; exhausted: boolean; exhaustedMissing?: string}>({key, entries: new Map(), exhausted: false});
  if (cache.current.key !== key) cache.current = {key, entries: new Map(), exhausted: false};

  const demand = useRef({ids: cardIds, key: ids});
  const engine = useRef<{key: string; wake: () => void} | null>(null);
  const visibility = auth.currentNaverVisibility?.();
  const demandAuthority = JSON.stringify([visibility?.context,
    cardIds.map(id => visibility?.cards[id]?.library ?? 0)]);
  useLayoutEffect(() => {
    demand.current = {ids: JSON.parse(ids) as string[], key: ids};
    if (engine.current?.key === key) engine.current.wake();
  }, [ids, key, demandAuthority]);
  useEffect(() => {
    const abort = new AbortController();
    const retained = cache.current;
    let running = false;
    const publish = () => setSnapshot({key, entries: Object.fromEntries(
      [...retained.entries].filter((entry): entry is [string, {url: string; publication?: NaverPublication}] => entry[1].url !== null))});
    publish();
    const current = () => !abort.signal.aborted && enabled && latestLifecycle.current.enabled &&
      latestLifecycle.current.key === key && latestAuth.current.savedPlaceRuntimeActive &&
      AppState.currentState === 'active' && latestAuth.current.currentSavedPlacePrincipalEpoch() === epoch &&
      (latestAuth.current.currentPlaceProjectionContext?.() ?? context) === context;
    const missing = () => demand.current.ids.filter(id => {
      const entry = retained.entries.get(id);
      return !entry || !naverPublicationCurrent(latestAuth.current.currentNaverVisibility?.(), entry.publication, id);
    });
    // Bind a completed search only to unresolved cards. Publications of cards
    // found by this traversal must not restart a search for a missing sibling.
    const missingAuthority = () => {
      const visibility = latestAuth.current.currentNaverVisibility?.();
      return JSON.stringify([visibility?.context,
        missing().map(id => [id, visibility?.cards[id]?.library ?? 0])]);
    };
    const subscription = AppState.addEventListener('change', (state) => {
      abort.abort();
      setSnapshot({key: '', entries: {}});
      if (state === 'active') setForeground(value => value + 1);
    });
    const pump = async () => {
      if (running || !current() || !missing().length ||
          retained.exhaustedMissing === missingAuthority()) return;
      running = true;
      try {
        if (retained.exhausted) { retained.cursor = undefined; retained.exhausted = false; }
        const seen = new Set<string>();
        const initialCursor = retained.cursor, initialDemand = demand.current.key;
        let cursor = initialCursor, restarted = false;
        while (current() && missing().length > 0) {
          const result = await latestAuth.current.requestSavedPlaceLibrary({q: null, category: 'ALL',
            favoriteOnly: false, execution: 'ALL', sort: 'RECENT', limit: 20, cursor}, false, abort.signal);
          if (!current() || result.kind !== 'success') return;
          for (const item of result.value.items) {
            if (naverPublicationCurrent(latestAuth.current.currentNaverVisibility?.(), result.publication, item.cardId)) {
              retained.entries.delete(item.cardId);
              retained.entries.set(item.cardId, {url: item.thumbnail?.url ?? null, publication: result.publication});
            }
            while (retained.entries.size > 512) {
              const evicted = [...retained.entries.keys()].find(id => !demand.current.ids.includes(id))
                ?? retained.entries.keys().next().value!;
              retained.entries.delete(evicted);
            }
          }
          publish();
          const next = result.value.page.nextCursor;
          retained.cursor = next ?? undefined;
          retained.exhausted = next === null;
          // An evicted previous card (or a changed demand during the flight) may
          // lie before this cursor. Restart at most once; absent cards terminate.
          if (next === null && missing().length > 0 && !restarted &&
              (initialCursor !== undefined || initialDemand !== demand.current.key)) {
            restarted = true; cursor = undefined; seen.clear();
            retained.cursor = undefined; retained.exhausted = false;
            continue;
          }
          if (next === null || seen.has(next)) {
            retained.exhaustedMissing = missingAuthority();
            return;
          }
          seen.add(next); cursor = next;
        }
      } finally { running = false; }
    };
    const mountedEngine = {key, wake: () => {void pump().catch(() => undefined);}};
    engine.current = mountedEngine;
    mountedEngine.wake();
    return () => {
      abort.abort(); subscription.remove();
      if (engine.current === mountedEngine) engine.current = null;
    };
  }, [enabled, key]);
  const urls = enabled && snapshot.key === key &&
    auth.currentSavedPlacePrincipalEpoch() === epoch && (auth.currentPlaceProjectionContext?.() ?? context) === context
    ? Object.fromEntries(Object.entries(snapshot.entries).filter(([id, entry]) =>
      cardIds.includes(id) && naverPublicationCurrent(auth.currentNaverVisibility?.(), entry.publication, id)).map(([id, entry]) => [id, entry.url]))
    : {};
  return children(urls);
}

function SharedSavedPlaceImagesQuery(
  props: Props & { auth: NonNullable<ReturnType<typeof useOptionalNativeAuthForPlaceImages>> },
) {
  const { auth } = props,
    client = auth.sharedEnrichment!;
  const active =
    props.active !== false &&
    (props.ownerEpoch === undefined || props.ownerEpoch === auth.savedPlacePrincipalEpoch) &&
    auth.savedPlaceRuntimeActive &&
    auth.state.phase === 'authenticated' &&
    !auth.state.policyAcceptanceRequired;
  const ids = props.cardIds.join(','),
    epoch = auth.savedPlacePrincipalEpoch;
  const live = useRef({ active, ids, epoch, client, token: {} });
  if (
    live.current.active !== active ||
    live.current.ids !== ids ||
    live.current.epoch !== epoch ||
    live.current.client !== client
  )
    live.current = { active, ids, epoch, client, token: {} };
  const token = live.current.token;
  useEffect(() => {
    live.current.active = active;
    return () => {
      live.current.active = false;
    };
  }, [active]);
  return (
    <SharedEnrichmentQuery
      client={client}
      cardIds={props.cardIds}
      recoveryGeneration={props.recoveryGeneration}
      retainLoadedPhotos={props.retainLoadedPhotos}
      projection={props.projection ?? 'SUMMARY'}
      active={active}
    >
      {(photos, snapshot) => {
        const versions = Object.fromEntries(
          Object.entries(snapshot)
            .filter(([id]) => props.cardIds.includes(id))
            .map(([id, item]) => [
              id,
              `${epoch}:${item.publicPlaceId}:${item.incarnationId}:${item.generation}:${item.publicationRevision}`,
            ]),
        );
        const current = (id: string, imageId: string) => {
          const item = client.snapshot()[id],
            previous = snapshot[id];
          return (
            live.current.active &&
            live.current.token === token &&
            AppState.currentState === 'active' &&
            auth.currentSavedPlacePrincipalEpoch() === epoch &&
            props.cardIds.includes(id) &&
            !!item &&
            !!previous &&
            item.incarnationId === previous.incarnationId &&
            item.generation === previous.generation &&
            item.publicationRevision === previous.publicationRevision &&
            item.publicPlaceId === previous.publicPlaceId &&
            item.images.some((image) => image.id === imageId)
          );
        };
        return props.children(
          photos,
          (id, imageId) => {
            if (current(id, imageId)) client.decodedFailed(id, imageId);
          },
          {
            displayScope: JSON.stringify([epoch, auth.placeProjectionContext]),
            displayActive: active && AppState.currentState === 'active' && auth.currentSavedPlacePrincipalEpoch() === epoch,
            revisionByCardId: versions,
            loadingCardIds: active ? client.loadingPhotoCardIds(props.cardIds) : props.cardIds,
            fallbackCardIds: active ? client.photoFallbackCardIds(props.cardIds) : [],
            onSelectionChange: (id, imageId) => {
              if (current(id, imageId)) client.selectImage(id, imageId);
            },
          },
        );
      }}
    </SharedEnrichmentQuery>
  );
}

function LegacySavedPlaceImagesQuery({
  retainLoadedPhotos = false,
  cardIds,
  generation,
  ownerEpoch,
  active = true,
  port: supplied,
  children,
}: Props) {
  const auth = useImageAuth();
  const port = supplied ?? auth;
  const config = displayConfig();
  const epoch = ownerEpoch ?? port?.ownerEpoch ?? null;
  const [foreground, setForeground] = useState(isForeground);
  useEffect(() => subscribeForeground(setForeground), []);
  const scope = useMemo(
    () => ({
      plan: new PlaceImagesBatchPlan(),
      epoch,
      generation,
      origin: config.origin,
      context: port?.context,
      publications: new Map<string, NaverPublication | undefined>(),
      completedReads: new Set<string>(),
      failedReads: new Set<string>(),
      failedImages: new Set<string>(),
    }),
    [epoch, generation, config.origin, port?.context],
  );
  // Display-only carry-over between list generations; publications are never restamped.
  const retained = useRef<{key: string; entries: Record<string, {
    item: PlaceImagesProjection[string]; publication: NaverPublication | undefined;
  }>}>({key: '', entries: {}});
  const retentionKey = JSON.stringify([epoch, port?.context, config.origin]);
  if (retained.current.key !== retentionKey)
    retained.current = {key: retentionKey, entries: {}};
  const live = useRef({ scope, port, active, enabled: config.enabled, origin: config.origin });
  useLayoutEffect(() => {
    live.current = { scope, port, active, enabled: config.enabled, origin: config.origin };
  }, [scope, port, active, config.enabled, config.origin]);
  const ids = useRef(cardIds);
  useLayoutEffect(() => {
    ids.current = cardIds;
  }, [cardIds]);
  const [shown, setShown] = useState<{ scope: typeof scope; images: PlaceImagesProjection } | null>(
    null,
  );
  const engine = useRef<{ scope: typeof scope; wake: () => void } | null>(null);
  const ready =
    config.enabled &&
    config.origin !== null &&
    active &&
    foreground &&
    port?.ready === true &&
    epoch !== null &&
    port.ownerEpoch === epoch;

  useEffect(() => {
    if (!ready) return;
    let ended = false,
      running = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let flight: { controller: AbortController; dispatch: PlaceImagesDispatch } | null = null;
    const current = () =>
      !ended &&
      live.current.scope === scope &&
      live.current.active &&
      live.current.enabled &&
      live.current.origin !== null &&
      isForeground() &&
      live.current.port?.ready === true &&
      live.current.port.currentOwner() === scope.epoch &&
      (live.current.port.currentContext === undefined ||
        live.current.port.currentContext() === scope.context);
    const publish = () => {
      if (current()) setShown({ scope, images: scope.plan.snapshot() });
    };
    const pump = async () => {
      if (!current() || running) return;
      clearTimeout(timer);
      const dispatch = scope.plan.take(Date.now());
      if (dispatch === null) {
        const delay = scope.plan.delay(Date.now());
        if (delay !== null) timer = setTimeout(() => void pump(), delay);
        else {
          // Exhausted polling is a retry placeholder, never an endless spinner.
          for (const [id, item] of Object.entries(scope.plan.snapshot()))
            if (item.status === 'PENDING') scope.failedReads.add(id);
          publish();
        }
        return;
      }
      running = true;
      const controller = new AbortController();
      flight = { controller, dispatch };
      let finish!: (result: NativePlaceImagesReadResult) => void;
      const deadline = new Promise<NativePlaceImagesReadResult>((resolve) => {
        finish = resolve;
      });
      const expire = () => {
        controller.abort();
        finish({ kind: 'unavailable' });
      };
      const timeout = setTimeout(expire, dispatch.deadlineMs);
      const cancel = () => finish({ kind: 'unavailable' });
      controller.signal.addEventListener('abort', cancel, { once: true });
      try {
        const request = live.current.port?.request;
        const result = await Promise.race([
          Promise.resolve()
            .then(() =>
              current() && !controller.signal.aborted && request !== undefined
                ? request(dispatch.cardIds, controller.signal)
                : ({ kind: 'unavailable' } as const),
            )
            .catch(() => ({ kind: 'unavailable' }) as const),
          deadline,
        ]);
        if (current()) {
          const accepted = scope.plan.settle(dispatch, result, Date.now());
          if (accepted && result.kind === 'success') {
            for (const item of result.response.items) {
              scope.completedReads.add(item.cardId);
              scope.failedReads.delete(item.cardId);
              scope.publications.set(item.cardId, result.publication);
            }
          } else for (const id of dispatch.cardIds) scope.failedReads.add(id);
          publish();
        } else scope.plan.cancel(dispatch, Date.now());
      } finally {
        clearTimeout(timeout);
        controller.signal.removeEventListener('abort', cancel);
        controller.abort();
        flight = null;
        running = false;
        if (current()) void pump();
      }
    };
    engine.current = { scope, wake: () => void pump() };
    try {
      scope.plan.add(ids.current);
    } catch {
      /* Invalid local identity stays on fallback. */
    }
    publish();
    void pump();
    return () => {
      ended = true;
      clearTimeout(timer);
      if (flight !== null) {
        scope.plan.cancel(flight.dispatch, Date.now());
        flight.controller.abort();
      }
      if (engine.current?.scope === scope) engine.current = null;
    };
  }, [scope, ready]);

  const cardKey = cardIds.join(',');
  useEffect(() => {
    try {
      scope.plan.add(ids.current);
    } catch {
      return;
    }
    if (engine.current?.scope === scope) engine.current.wake();
  }, [cardKey, scope]);
  const visible =
    ready && isForeground() && port?.currentOwner() === epoch && shown?.scope === scope;
  const visibility = port?.currentVisibility?.() ?? port?.visibility;
  const currentImages = visible
    ? Object.fromEntries(
        Object.entries(shown.images).filter(([id]) =>
          naverPublicationCurrent(visibility, scope.publications.get(id), id),
        ),
      )
    : EMPTY;
  const acceptedImages: Record<string, PlaceImagesProjection[string]> = {...currentImages};
  const displayPublications = new Map(scope.publications);
  for (const id of Object.keys(retained.current.entries)) {
    const previous = retained.current.entries[id]!;
    if (!retainLoadedPhotos || !cardIds.includes(id) || scope.completedReads.has(id) ||
        scope.failedReads.has(id) || !naverPublicationCurrent(visibility, previous.publication, id)) {
      delete retained.current.entries[id];
    } else if (ready && isForeground() && port?.currentOwner() === epoch &&
        (port.currentContext === undefined || port.currentContext() === scope.context) && !acceptedImages[id]) {
      acceptedImages[id] = previous.item;
      displayPublications.set(id, previous.publication);
    }
  }
  const imageKey = (id: string, image: {id: string; url: string}) =>
    JSON.stringify([id, image.id, image.url, displayPublications.get(id) ?? null]);
  const images = Object.fromEntries(Object.entries(acceptedImages).map(([id, item]) =>
    [id, {...item, images: item.images.filter(image => !scope.failedImages.has(imageKey(id, image)))}]));
  if (retainLoadedPhotos) for (const [id, item] of Object.entries(images)) {
    if (item.images.length) retained.current.entries[id] = {item, publication: displayPublications.get(id)};
    else delete retained.current.entries[id];
  }
  return children(images, (id, imageId) => {
    const item = acceptedImages[id], image = item?.images.find(value => value.id === imageId);
    if (!image || live.current.scope !== scope || !live.current.active || !isForeground() ||
        live.current.port?.currentOwner() !== epoch ||
        (live.current.port.currentContext !== undefined && live.current.port.currentContext() !== scope.context) ||
        !naverPublicationCurrent(live.current.port.currentVisibility?.() ?? visibility, displayPublications.get(id), id)) return;
    scope.failedImages.add(imageKey(id, image));
    setShown({scope, images: scope.plan.snapshot()});
  }, {
    displayScope: JSON.stringify([epoch, scope.context, config.origin]),
    displayActive: active && isForeground() && epoch !== null && port?.currentOwner() === epoch &&
      (port.ready || !config.enabled) &&
      (port.currentContext === undefined || port.currentContext() === scope.context),
    loadingCardIds: ready ? cardIds.filter(id =>
      !scope.failedReads.has(id) && (!images[id] || images[id].status === 'PENDING'))
      : config.enabled && config.origin !== null && epoch !== null ? cardIds : [],
    fallbackCardIds: !config.enabled ? cardIds : cardIds.filter(id => {
      const item = acceptedImages[id];
      return item && scope.completedReads.has(id) &&
        (item.status === 'EMPTY' || (item.images.length > 0 && images[id]?.images.length === 0));
    }),
    revisionByCardId: Object.fromEntries(
      Object.keys(images).map((id) => [
        id,
        JSON.stringify([scope.epoch, scope.context, scope.publications.get(id) ?? null]),
      ]),
    ),
  });
}

const displayConfig = () =>
  placeImagesDisplayConfig(
    process.env.EXPO_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED,
    process.env.EXPO_PUBLIC_PINPOP_PLACE_IMAGES_PUBLIC_ORIGIN,
  );
const isForeground = () => AppState.currentState === 'active';
function subscribeForeground(update: (active: boolean) => void) {
  const subscription = AppState.addEventListener('change', (state) => update(state === 'active'));
  return () => subscription.remove();
}
function useImageAuth(): PlaceImagesClientPort | null {
  const auth = useOptionalNativeAuthForPlaceImages();
  return auth === null
    ? null
    : {
        context: auth.placeProjectionContext,
        currentContext: auth.currentPlaceProjectionContext,
        visibility: auth.naverVisibility,
        currentVisibility: auth.currentNaverVisibility,
        ownerEpoch: auth.savedPlacePrincipalEpoch,
        ready:
          auth.placeImagesEnabled !== false &&
          auth.savedPlaceRuntimeActive &&
          auth.state.phase === 'authenticated' &&
          !auth.state.policyAcceptanceRequired,
        currentOwner: () =>
          auth.savedPlaceRuntimeActive ? auth.currentSavedPlacePrincipalEpoch() : null,
        request: auth.requestSavedPlaceImages,
      };
}
