import type {NativeLibraryPage} from '../auth/saved-place-library-list-request';
import {naverPublicationCurrent, withoutNaverLibraryKeywords, withoutNaverKeywords, type NaverPublication, type NaverVisibilitySnapshot} from '../auth/place-projections';
import type {ClientLibraryResponse, ClientLibraryItem} from '@pinpop/shared';
import type { SavedPlaceLibraryAuthProjection } from '@pinpop/shared/saved-place-card-library-list-client';
import {isSavedPlaceLibraryVenueFilter} from '@pinpop/shared/saved-place-library-ux';
import type {
  SavedPlaceLibraryExecution,
  SavedPlaceLibraryFavoriteResponse,
  SavedPlaceLibraryKeywordsResponse,
  SavedPlaceLibraryQueryCategory,
  SavedPlaceLibraryArchiveQueryInput,
  SavedPlaceLibraryRemovalResponse,
  SavedPlaceLibrarySort,
  SavedPlaceLibraryVenueFilter,
} from '@pinpop/shared/saved-place-library-ux';

import type { NativeSavedPlacePrivateRequestResult } from '../auth';

export type ArchivePrimaryFilter =
  'ALL' | 'FAVORITE' | Exclude<SavedPlaceLibraryQueryCategory, 'ALL'> | SavedPlaceLibraryVenueFilter;

export interface NativeArchiveQueryState {
  readonly q: string | null;
  readonly primary: ArchivePrimaryFilter;
  readonly execution: SavedPlaceLibraryExecution;
  readonly sort: SavedPlaceLibrarySort;
}

export const applyNativeArchiveSearch = (
  query: NativeArchiveQueryState,
  q: string | null,
): NativeArchiveQueryState => ({ ...query, q, execution: 'ALL' });

export type NativeArchiveSheet =
  | Readonly<{ kind: 'more'; cardId: string }>
  | Readonly<{ kind: 'keywords'; cardId: string }>
  | Readonly<{ kind: 'delete'; cardId: string }>
  | Readonly<{ kind: 'sort' }>
  | null;

export interface FrozenMutation {
  readonly action: 'favorite' | 'remove';
  readonly cardId: string;
  readonly displayName: string;
  readonly revision: number;
  readonly favorite: boolean | null;
  readonly idempotencyKey: string;
}

type NativeArchiveNonAutomaticAuthProjection = Exclude<
  SavedPlaceLibraryAuthProjection,
  { result: 'auto-auth-once' }
>;

export type NativeArchiveAuthRecoveryTarget =
  | Readonly<{ kind: 'initial'; query: NativeArchiveQueryState; retain: boolean }>
  | Readonly<{ kind: 'append'; cursor: string; query: NativeArchiveQueryState }>
  | Readonly<{ kind: 'keywords'; cardId: string }>
  | Readonly<{ kind: 'mutation'; attempt: FrozenMutation }>;

export interface NativeArchiveAuthRecovery {
  readonly key: string;
  readonly projection: NativeArchiveNonAutomaticAuthProjection;
  readonly target: NativeArchiveAuthRecoveryTarget;
}

export interface NativeArchiveState {
  /** First-page refresh identity; appending and card mutations keep the image batch. */
  readonly imageGeneration?: number;
  readonly imageRecoveryGeneration?: number;
  readonly venueFilters?: boolean;
  readonly query: NativeArchiveQueryState;
  readonly phase: 'idle' | 'loading' | 'loaded' | 'error';
  readonly response: ClientLibraryResponse | null;
  readonly items: readonly ClientLibraryItem[];
  readonly append: 'idle' | 'loading' | 'error' | 'refresh' | 'end';
  readonly sheet: NativeArchiveSheet;
  readonly keywords: 'idle' | 'loading' | 'error' | SavedPlaceLibraryKeywordsResponse;
  readonly pendingCardIds: readonly string[];
  /** Presentation only; server values and revisions remain authoritative. */
  readonly optimisticFavorites?: Readonly<Record<string, boolean>>;
  readonly frozenMutations: readonly FrozenMutation[];
  readonly authRecoveries: readonly NativeArchiveAuthRecovery[];
  readonly notice: Readonly<{
    id: number;
    tone: 'success' | 'neutral' | 'error';
    message: string;
  }> | null;
  readonly scrollOffset: number;
  readonly scrollResetGeneration?: number;
  readonly invalidated: boolean;
}

export interface NativeArchiveListRuntimePort {
  readonly currentNaverVisibility?: () => NaverVisibilitySnapshot | undefined;
  readonly list: (
    query: SavedPlaceLibraryArchiveQueryInput,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlacePrivateRequestResult<ClientLibraryResponse>>;
  readonly keywords: (
    cardId: string,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlacePrivateRequestResult<SavedPlaceLibraryKeywordsResponse>>;
  readonly favorite: (
    cardId: string,
    revision: number,
    favorite: boolean,
    idempotencyKey: string,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlacePrivateRequestResult<SavedPlaceLibraryFavoriteResponse>>;
  readonly remove: (
    cardId: string,
    revision: number,
    idempotencyKey: string,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlacePrivateRequestResult<SavedPlaceLibraryRemovalResponse>>;
  readonly recoverAuth: (
    projection: Extract<SavedPlaceLibraryAuthProjection, { result: 'auto-auth-once' }>,
    expectedPrincipalEpoch: number,
  ) => Promise<boolean>;
  readonly confirmSession: (expectedPrincipalEpoch: number) => Promise<boolean>;
  readonly requestAuthHandoff: (
    action: 'login' | 'show-policy-consent',
    expectedPrincipalEpoch: number,
  ) => Promise<void>;
  readonly now: () => number;
  readonly createIdempotencyKey: () => Promise<string>;
}

const DEFAULT_QUERY: NativeArchiveQueryState = {
  q: null,
  primary: 'ALL',
  execution: 'ALL',
  sort: 'RECENT',
};

const initial = (): NativeArchiveState => ({
  query: DEFAULT_QUERY,
  phase: 'idle',
  response: null,
  items: [],
  append: 'idle',
  sheet: null,
  keywords: 'idle',
  pendingCardIds: [],
  frozenMutations: [],
  authRecoveries: [],
  notice: null,
  scrollOffset: 0,
  invalidated: false,
});

const venueFallback = (query: NativeArchiveQueryState, value: NativeLibraryPage): boolean =>
  isSavedPlaceLibraryVenueFilter(query.primary) && value.query.category === 'ALL' && !value.venueFilters;

const requestQuery = (
  query: NativeArchiveQueryState,
  cursor?: string,
): SavedPlaceLibraryArchiveQueryInput => ({
  q: query.q,
  category: query.primary === 'FAVORITE' ? 'ALL' : query.primary,
  favoriteOnly: query.primary === 'FAVORITE',
  execution: query.execution,
  sort: query.sort,
  cursor,
  limit: 20,
});

const without = (values: readonly string[], value: string) =>
  values.filter((candidate) => candidate !== value);
const withValue = (values: readonly string[], value: string) =>
  values.includes(value) ? values : [...values, value];
const sameQuery = (left: NativeArchiveQueryState, right: NativeArchiveQueryState) =>
  left.q === right.q &&
  left.primary === right.primary &&
  left.execution === right.execution &&
  left.sort === right.sort;

const libraryContentKey = ({ page, ...content }: ClientLibraryResponse): string =>
  // A newly issued opaque cursor is not a change to the displayed first page.
  JSON.stringify({ ...content, page: { limit: page.limit, hasNext: page.nextCursor !== null } });

const authRecoveryKey = (target: NativeArchiveAuthRecoveryTarget): string => {
  switch (target.kind) {
    case 'initial':
      return 'initial';
    case 'append':
      return `append:${target.cursor}`;
    case 'keywords':
      return `keywords:${target.cardId}`;
    case 'mutation':
      return `mutation:${target.attempt.cardId}`;
  }
};

const withoutAuthRecovery = (
  recoveries: readonly NativeArchiveAuthRecovery[],
  predicate: (recovery: NativeArchiveAuthRecovery) => boolean,
) => recoveries.filter((recovery) => !predicate(recovery));

const withAuthRecovery = (
  recoveries: readonly NativeArchiveAuthRecovery[],
  projection: NativeArchiveNonAutomaticAuthProjection,
  target: NativeArchiveAuthRecoveryTarget,
): readonly NativeArchiveAuthRecovery[] => {
  const key = authRecoveryKey(target);
  return [
    ...recoveries.filter((recovery) => recovery.key !== key),
    Object.freeze({ key, projection, target }),
  ];
};

export const selectOrphanedNativeArchiveMutations = (
  state: Pick<NativeArchiveState, 'frozenMutations' | 'items'>,
): readonly FrozenMutation[] => {
  const visibleCardIds = new Set(state.items.map(({ cardId }) => cardId));
  return state.frozenMutations.filter(({ cardId }) => !visibleCardIds.has(cardId));
};

type Listener = () => void;

export class NativeArchiveListController {
  private state: NativeArchiveState = initial();
  private readonly publications = new Map<string, NaverPublication | undefined>();
  private responsePublication: NaverPublication | undefined;
  private keywordPublication: NaverPublication | undefined;
  private visibility: NaverVisibilitySnapshot | undefined;
  applyNaverVisibility(visibility: NaverVisibilitySnapshot | undefined): void {
    if (this.visibility === visibility) return;
    this.visibility = visibility;
    this.publish(this.state);
  }
  private filterVisibility(next: NativeArchiveState): NativeArchiveState {
    const visibility = this.port.currentNaverVisibility?.() ?? this.visibility;
    if (visibility === undefined) return next;
    const keep = (id: string, publication: NaverPublication | undefined) => naverPublicationCurrent(visibility, publication, id);
    return {...next,
      items: next.items.map(item => keep(item.cardId, this.publications.get(item.cardId)) ? item : withoutNaverLibraryKeywords(item)),
      response: next.response === null ? null : {...next.response, items: next.response.items.map(item =>
        keep(item.cardId, this.responsePublication) ? item : withoutNaverLibraryKeywords(item))} as ClientLibraryResponse,
      keywords: typeof next.keywords === 'string' || keep(next.keywords.cardId, this.keywordPublication)
        ? next.keywords : withoutNaverKeywords(next.keywords)};
  }
  private readonly listeners = new Set<Listener>();
  private generation = 0;
  private imageGeneration = 0;
  private keywordGeneration = 0;
  private noticeGeneration = 0;
  private listAbort: AbortController | null = null;
  private backgroundListAbort: AbortController | null = null;
  private firstPage: ClientLibraryResponse | null = null;
  private keywordAbort: AbortController | null = null;
  private appendCursor: string | null = null;
  private readonly consumedAppendCursors = new Set<string>();
  private readonly auxiliaryAborts = new Set<AbortController>();
  private readonly inFlightMutations = new Map<string, FrozenMutation>();
  private readonly preparingMutationCards = new Map<string, object>();
  private readonly confirmingAuthRecoveryKeys = new Set<string>();
  private visible = false;
  private disposed = false;

  constructor(
    readonly principalEpoch: number,
    private port: NativeArchiveListRuntimePort,
  ) {}

  updatePort(port: NativeArchiveListRuntimePort): void {
    this.port = port;
  }

  subscribe = (listener: Listener): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  snapshot = (): NativeArchiveState => this.state;

  private publish(next: NativeArchiveState): void {
    if (this.disposed) return;
    this.state = this.filterVisibility(next);
    for (const listener of this.listeners) listener();
  }

  setVisible(visible: boolean): void {
    if (this.disposed || this.visible === visible) return;
    this.visible = visible;
    if (!visible) {
      const interruptedList = this.listAbort !== null;
      this.generation += 1;
      this.keywordGeneration += 1;
      this.listAbort?.abort();
      this.listAbort = null;
      this.backgroundListAbort = null;
      this.keywordAbort?.abort();
      this.keywordAbort = null;
      this.appendCursor = null;
      for (const abort of this.auxiliaryAborts) abort.abort();
      this.auxiliaryAborts.clear();
      const frozen = [...this.inFlightMutations.values()];
      this.inFlightMutations.clear();
      this.preparingMutationCards.clear();
      this.publish({
        ...this.state,
        phase: this.state.response === null ? 'idle' : 'loaded',
        append: this.state.response?.page.nextCursor === null ? 'end' : 'idle',
        pendingCardIds: [],
        optimisticFavorites: {},
        frozenMutations: [
          ...this.state.frozenMutations.filter(
            (attempt) => !frozen.some(({ cardId }) => cardId === attempt.cardId),
          ),
          ...frozen,
        ],
        authRecoveries: this.state.authRecoveries.filter(
          ({ target }) => target.kind === 'mutation',
        ),
        sheet: null,
        keywords: 'idle',
        invalidated:
          this.state.invalidated ||
          this.state.frozenMutations.length > 0 ||
          frozen.length > 0 ||
          interruptedList,
      });
      return;
    }
    // Each visible entry reads current keywords while retaining the previous list and scroll.
    void this.loadFirst(this.state.response !== null);
  }

  dispose(): void {
    if (this.disposed) return;
    this.setVisible(false);
    this.disposed = true;
    this.state = initial();
    this.firstPage = null;
    this.listeners.clear();
  }

  setScrollOffset(scrollOffset: number): void {
    if (
      this.disposed ||
      !Number.isFinite(scrollOffset) ||
      scrollOffset < 0 ||
      this.state.scrollOffset === scrollOffset
    )
      return;
    this.publish({ ...this.state, scrollOffset });
  }

  setQuery(query: NativeArchiveQueryState): void {
    if (this.disposed || (isSavedPlaceLibraryVenueFilter(query.primary) && !this.state.venueFilters)) return;
    if (!sameQuery(this.state.query, query)) {
      this.publish({ ...this.state, scrollOffset: 0 });
    }
    void this.loadFirst(false, query);
  }

  retryInitial(): void {
    const recovery = this.state.authRecoveries.find(({ target }) => target.kind === 'initial');
    if (recovery !== undefined) {
      this.activateAuthRecovery(recovery.key);
      return;
    }
    void this.loadFirst(this.state.response !== null || this.state.items.length > 0);
  }

  refresh(): void {
    this.publish({...this.state,imageRecoveryGeneration:(this.state.imageRecoveryGeneration ?? 0)+1});
    if (!this.visible) {
      this.publish({ ...this.state, invalidated: true });
      return;
    }
    void this.loadFirst(true);
  }

  private sharedInvalidationQueued = false;
  invalidateShared(): void {
    if(this.sharedInvalidationQueued || this.disposed)return;
    this.sharedInvalidationQueued=true;
    queueMicrotask(()=>{
      this.sharedInvalidationQueued=false;
      if(this.disposed)return;
      this.keywordGeneration++; this.keywordAbort?.abort();this.keywordAbort=null;
      // Shared facts invalidate derived keywords/search/cursors, not the owned
      // base cards. Emptying the grid unmounts every decoded photo on each poll.
      // Keyword-dependent searches must still discard their stale matches.
      const retain = this.state.query.q === null && this.state.items.length > 0;
      const items = retain ? this.state.items.map(withoutNaverLibraryKeywords) : [];
      const response = retain && this.state.response !== null ? {
        ...this.state.response,
        items: this.state.response.items.map(withoutNaverLibraryKeywords),
        page: {...this.state.response.page, nextCursor: null},
      } as ClientLibraryResponse : null;
      this.firstPage = null;
      this.appendCursor = null;
      this.consumedAppendCursors.clear();
      this.publications.clear();
      this.responsePublication = undefined;
      this.keywordPublication = undefined;
      this.publish({...this.state, keywords:'idle', items, response, append:'end', invalidated:true});
      if(this.visible) {void this.loadFirst(retain, this.state.query, retain); if(this.state.sheet?.kind === 'keywords')void this.openKeywords(this.state.sheet.cardId);}
    });
  }
  revalidateShared(): void {
    if (!this.visible || this.disposed || this.listAbort !== null ||
        this.state.phase === 'loading' || this.preparingMutationCards.size > 0 ||
        this.state.authRecoveries.some(({ target }) => target.kind === 'initial') ||
        this.inFlightMutations.size > 0) return;
    const retain = this.state.response !== null || this.state.items.length > 0;
    void this.loadFirst(retain, this.state.query, this.state.phase === 'loaded');
  }

  private reloadKeywordsAfterRevalidation(
    before: NaverVisibilitySnapshot | undefined,
    publication: NaverPublication | undefined,
  ): void {
    const { sheet, keywords } = this.state;
    if (sheet?.kind !== 'keywords' || keywords === 'idle' || keywords === 'error' ||
        !before || publication?.channel !== 'library' || before.context !== publication.context) return;
    const visibility = this.port.currentNaverVisibility?.() ?? this.visibility;
    // A fresh list cannot attest to the fourth and later keywords on the open sheet.
    if (visibility && !naverPublicationCurrent(before, publication, sheet.cardId) &&
        naverPublicationCurrent(visibility, publication, sheet.cardId)) {
      void this.openKeywords(sheet.cardId);
    }
  }

  private cancelBackgroundRevalidation(): void {
    if (this.backgroundListAbort === null) return;
    this.backgroundListAbort.abort();
    if (this.listAbort === this.backgroundListAbort) this.listAbort = null;
    this.backgroundListAbort = null;
  }
  invalidate(): void {
    if (!this.visible) {
      this.publish({ ...this.state, invalidated: true });
      return;
    }
    void this.loadFirst(true);
  }

  private async withAuth<T>(
    invoke: (alreadyRanAutomaticAuth: boolean) => Promise<NativeSavedPlacePrivateRequestResult<T>>,
    signal: AbortSignal,
  ): Promise<NativeSavedPlacePrivateRequestResult<T>> {
    let result = await invoke(false);
    if (signal.aborted || !this.visible || this.disposed) {
      return { kind: 'transport', outcomeUnknown: false };
    }
    if (result.kind !== 'auth' || result.projection.result !== 'auto-auth-once') return result;
    const recovered = await this.port.recoverAuth(result.projection, this.principalEpoch);
    if (signal.aborted || !this.visible || this.disposed) {
      return { kind: 'transport', outcomeUnknown: false };
    }
    if (!recovered) {
      return {
        kind: 'auth',
        projection: {
          result: 'auth-required',
          cleanup: result.projection.cleanup,
          action: 'login',
        },
      };
    }
    result = await invoke(true);
    return result;
  }

  private async loadFirst(retain: boolean, query = this.state.query, background = false): Promise<void> {
    if (!this.visible || this.disposed) return;
    const token = ++this.generation;
    this.listAbort?.abort();
    const abort = new AbortController();
    this.listAbort = abort;
    this.backgroundListAbort = background ? abort : null;
    const revalidationVisibility = background ? this.port.currentNaverVisibility?.() ?? this.visibility : undefined;
    if (!background) {
      this.appendCursor = null;
      this.consumedAppendCursors.clear();
      this.publish({
        ...this.state,
        imageGeneration: ++this.imageGeneration,
        query,
        phase: 'loading',
        response: retain ? this.state.response : null,
        items: retain ? this.state.items : [],
        append: 'idle',
        authRecoveries: withoutAuthRecovery(
          this.state.authRecoveries,
          ({ target }) => target.kind === 'initial' || target.kind === 'append',
        ),
        invalidated: false,
      });
    }
    let result: NativeSavedPlacePrivateRequestResult<ClientLibraryResponse>;
    try {
      result = await this.withAuth(
        (afterAuth) => this.port.list(requestQuery(query), afterAuth, abort.signal),
        abort.signal,
      );
    } catch {
      if (abort.signal.aborted) return;
      result = { kind: 'transport', outcomeUnknown: false };
    }
    if (abort.signal.aborted || token !== this.generation || !this.visible || this.disposed) return;
    this.listAbort = null;
    this.backgroundListAbort = null;
    if (result.kind !== 'success') {
      if (background && result.kind !== 'auth') return;
      const target = Object.freeze({ kind: 'initial' as const, query, retain });
      this.publish({
        ...this.state,
        phase: 'error',
        authRecoveries:
          result.kind === 'auth' && result.projection.result !== 'auto-auth-once'
            ? withAuthRecovery(this.state.authRecoveries, result.projection, target)
            : this.state.authRecoveries,
        invalidated: retain,
      });
      return;
    }
    const fallback = venueFallback(query, result.value);
    const unchanged = background && !fallback && this.firstPage !== null &&
      libraryContentKey(this.firstPage) === libraryContentKey(result.value);
    if (unchanged) {
      this.firstPage = result.value;
      // Keep appended pages, scroll, sheets and image subscriptions on an unchanged read.
      // Only freshly returned rows receive the new authority stamp.
      const firstItems = new Map(result.value.items.map(item => [item.cardId, item]));
      for (const item of result.value.items) this.publications.set(item.cardId, result.publication);
      const items = this.state.items.map(item => {
        const fresh = firstItems.get(item.cardId);
        return fresh && JSON.stringify(fresh) !== JSON.stringify(item) ? fresh : item;
      });
      const firstPageOnly = items.length === result.value.items.length;
      if (firstPageOnly) this.responsePublication = result.publication;
      this.publish({
        ...this.state,
        items: items.every((item, index) => item === this.state.items[index]) ? this.state.items : items,
        response: firstPageOnly ? result.value : this.state.response,
        venueFilters: (result.value as NativeLibraryPage).venueFilters === true,
      });
      this.reloadKeywordsAfterRevalidation(revalidationVisibility, result.publication);
      return;
    }
    this.publishFirstPage(result, fallback ? {...query, primary: 'ALL'} : query, fallback);
    this.reloadKeywordsAfterRevalidation(revalidationVisibility, result.publication);
  }

  private publishFirstPage(
    result: Extract<NativeSavedPlacePrivateRequestResult<ClientLibraryResponse>, {kind: 'success'}>,
    query: NativeArchiveQueryState,
    resetScroll: boolean,
  ): void {
    this.firstPage = result.value;
    this.appendCursor = null;
    this.consumedAppendCursors.clear();
    this.publications.clear();
    for (const item of result.value.items) this.publications.set(item.cardId, result.publication);
    this.responsePublication = result.publication;
    const frozenMutations = this.state.frozenMutations.filter((attempt) => {
      const current = result.value.items.find(({ cardId }) => cardId === attempt.cardId);
      return attempt.action === 'remove'
        ? current !== undefined ||
            query.q !== null ||
            query.primary !== 'ALL' ||
            query.execution !== 'ALL' ||
            result.value.page.nextCursor !== null
        : current === undefined ||
            current.favorite !== attempt.favorite ||
            current.revision <= attempt.revision;
    });
    const sheetCardId =
      this.state.sheet !== null && 'cardId' in this.state.sheet ? this.state.sheet.cardId : null;
    const closeMissingCardSheet =
      sheetCardId !== null && !result.value.items.some(({ cardId }) => cardId === sheetCardId);
    if (closeMissingCardSheet) {
      this.keywordGeneration += 1;
      this.keywordAbort?.abort();
      this.keywordAbort = null;
    }
    this.publish({
      ...this.state,
      phase: 'loaded',
      query,
      venueFilters: (result.value as NativeLibraryPage).venueFilters === true,
      ...(resetScroll ? {
        scrollOffset: 0,
        scrollResetGeneration: (this.state.scrollResetGeneration ?? 0) + 1,
        imageGeneration: ++this.imageGeneration,
      } : {}),
      response: result.value,
      items: result.value.items,
      append: result.value.page.nextCursor === null ? 'end' : 'idle',
      authRecoveries: withoutAuthRecovery(
        this.state.authRecoveries,
        ({ target }) =>
          target.kind === 'initial' ||
          target.kind === 'append' ||
          (closeMissingCardSheet && target.kind === 'keywords'),
      ),
      frozenMutations,
      sheet: closeMissingCardSheet ? null : this.state.sheet,
      keywords: closeMissingCardSheet ? 'idle' : this.state.keywords,
      invalidated: false,
    });
  }

  async append(): Promise<void> {
    if (!this.visible || this.state.phase !== 'loaded') return;
    const cursor = this.state.response?.page.nextCursor ?? null;
    if (
      cursor === null ||
      this.appendCursor === cursor ||
      (this.state.append !== 'idle' && this.state.append !== 'error')
    )
      return;
    this.cancelBackgroundRevalidation();
    this.appendCursor = cursor;
    this.consumedAppendCursors.add(cursor);
    const query = this.state.query;
    const token = this.generation;
    const abort = new AbortController();
    this.listAbort = abort;
    this.publish({
      ...this.state,
      append: 'loading',
      authRecoveries: withoutAuthRecovery(
        this.state.authRecoveries,
        ({ target }) => target.kind === 'append',
      ),
    });
    let result: NativeSavedPlacePrivateRequestResult<ClientLibraryResponse>;
    try {
      result = await this.withAuth(
        (afterAuth) => this.port.list(requestQuery(query, cursor), afterAuth, abort.signal),
        abort.signal,
      );
    } catch {
      if (abort.signal.aborted) return;
      result = { kind: 'transport', outcomeUnknown: false };
    }
    if (abort.signal.aborted || token !== this.generation || !this.visible || this.disposed) return;
    this.listAbort = null;
    this.appendCursor = null;
    if (result.kind !== 'success') {
      const refresh =
        result.kind === 'problem' && result.problem.code === 'SAVED_PLACE_LIBRARY_CURSOR_INVALID';
      if (refresh && this.state.response?.schemaVersion === 'saved-place-library.neutral.v2') {
        await this.loadFirst(false, query);
        return;
      }
      const target = Object.freeze({ kind: 'append' as const, cursor, query });
      this.publish({
        ...this.state,
        append: refresh ? 'refresh' : 'error',
        authRecoveries:
          result.kind === 'auth' && result.projection.result !== 'auto-auth-once'
            ? withAuthRecovery(this.state.authRecoveries, result.projection, target)
            : this.state.authRecoveries,
      });
      return;
    }
    if (venueFallback(query, result.value)) {
      this.publishFirstPage(result, {...query, primary: 'ALL'}, true);
      return;
    }
    if ((result.value as NativeLibraryPage).sourceContract !== (this.state.response as NativeLibraryPage | null)?.sourceContract) {
      await this.loadFirst(false, query);
      return;
    }
    const known = new Set(this.state.items.map(({ cardId }) => cardId));
    for (const item of result.value.items) if (!known.has(item.cardId)) this.publications.set(item.cardId, result.publication);
    this.responsePublication = result.publication;
    const repeatedCursor =
      result.value.page.nextCursor !== null &&
      this.consumedAppendCursors.has(result.value.page.nextCursor);
    this.publish({
      ...this.state,
      response: result.value,
      venueFilters: (result.value as NativeLibraryPage).venueFilters === true,
      items: [
        ...this.state.items,
        ...result.value.items.filter(({ cardId }) => !known.has(cardId)),
      ],
      append: result.value.page.nextCursor === null ? 'end' : repeatedCursor ? 'refresh' : 'idle',
      authRecoveries: withoutAuthRecovery(
        this.state.authRecoveries,
        ({ target }) => target.kind === 'append',
      ),
    });
  }

  openSheet(sheet: NativeArchiveSheet): void {
    if (sheet?.kind !== 'keywords') {
      this.keywordGeneration += 1;
      this.keywordAbort?.abort();
      this.keywordAbort = null;
    }
    this.publish({
      ...this.state,
      sheet,
      keywords: 'idle',
      authRecoveries:
        sheet?.kind === 'keywords'
          ? this.state.authRecoveries
          : withoutAuthRecovery(
              this.state.authRecoveries,
              ({ target }) => target.kind === 'keywords',
            ),
    });
  }

  closeSheet(): void {
    this.keywordGeneration += 1;
    this.keywordAbort?.abort();
    this.keywordAbort = null;
    this.publish({
      ...this.state,
      sheet: null,
      keywords: 'idle',
      authRecoveries: withoutAuthRecovery(
        this.state.authRecoveries,
        ({ target }) => target.kind === 'keywords',
      ),
    });
  }

  async openKeywords(cardId: string): Promise<void> {
    if (!this.visible) return;
    const token = ++this.keywordGeneration;
    this.keywordAbort?.abort();
    const abort = new AbortController();
    this.keywordAbort = abort;
    this.auxiliaryAborts.add(abort);
    this.publish({
      ...this.state,
      sheet: { kind: 'keywords', cardId },
      keywords: 'loading',
      authRecoveries: withoutAuthRecovery(
        this.state.authRecoveries,
        ({ target }) => target.kind === 'keywords' && target.cardId === cardId,
      ),
    });
    let result: NativeSavedPlacePrivateRequestResult<SavedPlaceLibraryKeywordsResponse>;
    try {
      result = await this.withAuth(
        (afterAuth) => this.port.keywords(cardId, afterAuth, abort.signal),
        abort.signal,
      );
    } catch {
      result = { kind: 'transport', outcomeUnknown: false };
    }
    this.auxiliaryAborts.delete(abort);
    if (this.keywordAbort === abort) this.keywordAbort = null;
    if (abort.signal.aborted || token !== this.keywordGeneration || !this.visible) return;
    if (result.kind === 'success') this.keywordPublication = result.publication;
    const target = Object.freeze({ kind: 'keywords' as const, cardId });
    this.publish({
      ...this.state,
      keywords: result.kind === 'success' ? result.value : 'error',
      authRecoveries:
        result.kind === 'auth' && result.projection.result !== 'auto-auth-once'
          ? withAuthRecovery(this.state.authRecoveries, result.projection, target)
          : withoutAuthRecovery(
              this.state.authRecoveries,
              ({ target: candidate }) =>
                candidate.kind === 'keywords' && candidate.cardId === cardId,
            ),
    });
  }

  async favorite(item: ClientLibraryItem): Promise<void> {
    if (!this.visible || this.disposed || this.mutationBlocked(item.cardId)) return;
    this.cancelBackgroundRevalidation();
    const preparation = Object.freeze(Object.create(null)) as object;
    this.preparingMutationCards.set(item.cardId, preparation);
    const expectedGeneration = this.generation;
    this.publish({
      ...this.state,
      optimisticFavorites: { ...this.state.optimisticFavorites, [item.cardId]: !item.favorite },
    });
    try {
      let idempotencyKey: string;
      try {
        idempotencyKey = await this.port.createIdempotencyKey();
      } catch {
        this.publishMutationPreparationFailure(expectedGeneration);
        return;
      }
      if (!this.visible || this.disposed || this.generation !== expectedGeneration) return;
      const attempt: FrozenMutation = {
        action: 'favorite',
        cardId: item.cardId,
        displayName: item.displayName,
        revision: item.revision,
        favorite: !item.favorite,
        idempotencyKey,
      };
      await this.runMutation(attempt);
    } finally {
      if (this.preparingMutationCards.get(item.cardId) === preparation) {
        this.preparingMutationCards.delete(item.cardId);
        if (this.state.optimisticFavorites?.[item.cardId] !== undefined) {
          this.publish({
            ...this.state,
            optimisticFavorites: this.withoutOptimisticFavorite(item.cardId),
          });
        }
      }
    }
  }

  async remove(item: ClientLibraryItem): Promise<void> {
    if (this.mutationBlocked(item.cardId)) return;
    this.cancelBackgroundRevalidation();
    const preparation = Object.freeze(Object.create(null)) as object;
    this.preparingMutationCards.set(item.cardId, preparation);
    const expectedGeneration = this.generation;
    try {
      let idempotencyKey: string;
      try {
        idempotencyKey = await this.port.createIdempotencyKey();
      } catch {
        this.publishMutationPreparationFailure(expectedGeneration);
        return;
      }
      if (!this.visible || this.disposed || this.generation !== expectedGeneration) return;
      const attempt: FrozenMutation = {
        action: 'remove',
        cardId: item.cardId,
        displayName: item.displayName,
        revision: item.revision,
        favorite: null,
        idempotencyKey,
      };
      await this.runMutation(attempt);
    } finally {
      if (this.preparingMutationCards.get(item.cardId) === preparation) {
        this.preparingMutationCards.delete(item.cardId);
      }
    }
  }

  retryFrozen(cardId: string): void {
    const recovery = this.state.authRecoveries.find(
      ({ target }) => target.kind === 'mutation' && target.attempt.cardId === cardId,
    );
    if (recovery !== undefined) {
      this.activateAuthRecovery(recovery.key);
      return;
    }
    const attempt = this.state.frozenMutations.find((candidate) => candidate.cardId === cardId);
    if (attempt !== undefined) void this.runMutation(attempt);
  }

  retryFrozenFavorite(cardId: string): void {
    const recovery = this.state.authRecoveries.find(
      ({ target }) =>
        target.kind === 'mutation' &&
        target.attempt.cardId === cardId &&
        target.attempt.action === 'favorite',
    );
    if (recovery !== undefined) {
      this.activateAuthRecovery(recovery.key);
      return;
    }
    const attempt = this.state.frozenMutations.find(
      (candidate) => candidate.cardId === cardId && candidate.action === 'favorite',
    );
    if (attempt !== undefined) void this.runMutation(attempt);
  }

  private mutationBlocked(cardId: string): boolean {
    return (
      this.inFlightMutations.has(cardId) ||
      this.preparingMutationCards.has(cardId) ||
      this.state.frozenMutations.some((attempt) => attempt.cardId === cardId)
    );
  }

  private withoutOptimisticFavorite(cardId: string): Readonly<Record<string, boolean>> {
    return Object.fromEntries(
      Object.entries(this.state.optimisticFavorites ?? {}).filter(([id]) => id !== cardId),
    );
  }

  private publishMutationPreparationFailure(expectedGeneration: number): void {
    if (!this.visible || this.disposed || this.generation !== expectedGeneration) return;
    this.publish({
      ...this.state,
      notice: {
        id: ++this.noticeGeneration,
        tone: 'error',
        message: '요청을 준비하지 못했어요. 다시 시도해 주세요.',
      },
    });
  }

  private async runMutation(attempt: FrozenMutation): Promise<void> {
    if (!this.visible || this.inFlightMutations.has(attempt.cardId)) return;
    this.cancelBackgroundRevalidation();
    this.inFlightMutations.set(attempt.cardId, attempt);
    const abort = new AbortController();
    this.auxiliaryAborts.add(abort);
    this.publish({
      ...this.state,
      pendingCardIds: withValue(this.state.pendingCardIds, attempt.cardId),
      optimisticFavorites:
        attempt.action === 'favorite'
          ? { ...this.state.optimisticFavorites, [attempt.cardId]: attempt.favorite === true }
          : this.state.optimisticFavorites,
      frozenMutations: this.state.frozenMutations.filter(
        (candidate) => candidate.cardId !== attempt.cardId,
      ),
      authRecoveries: withoutAuthRecovery(
        this.state.authRecoveries,
        ({ target }) => target.kind === 'mutation' && target.attempt.cardId === attempt.cardId,
      ),
      notice: null,
    });
    let result: NativeSavedPlacePrivateRequestResult<
      SavedPlaceLibraryFavoriteResponse | SavedPlaceLibraryRemovalResponse
    >;
    try {
      result = await this.withAuth<
        SavedPlaceLibraryFavoriteResponse | SavedPlaceLibraryRemovalResponse
      >(
        (afterAuth) =>
          attempt.action === 'favorite'
            ? (this.port.favorite(
                attempt.cardId,
                attempt.revision,
                attempt.favorite === true,
                attempt.idempotencyKey,
                afterAuth,
                abort.signal,
              ) as Promise<
                NativeSavedPlacePrivateRequestResult<
                  SavedPlaceLibraryFavoriteResponse | SavedPlaceLibraryRemovalResponse
                >
              >)
            : (this.port.remove(
                attempt.cardId,
                attempt.revision,
                attempt.idempotencyKey,
                afterAuth,
                abort.signal,
              ) as Promise<
                NativeSavedPlacePrivateRequestResult<
                  SavedPlaceLibraryFavoriteResponse | SavedPlaceLibraryRemovalResponse
                >
              >),
        abort.signal,
      );
    } catch {
      if (abort.signal.aborted) return;
      result = { kind: 'transport', outcomeUnknown: true };
    }
    this.auxiliaryAborts.delete(abort);
    this.inFlightMutations.delete(attempt.cardId);
    if (abort.signal.aborted || !this.visible || this.disposed) return;
    const noticeId = ++this.noticeGeneration;
    if (result.kind === 'success') {
      const favoriteResult =
        attempt.action === 'favorite' ? (result.value as SavedPlaceLibraryFavoriteResponse) : null;
      const current = this.state.items.find(({ cardId }) => cardId === attempt.cardId);
      const stale = current !== undefined && result.value.revision < current.revision;
      const items = stale
        ? this.state.items
        : attempt.action === 'remove'
          ? this.state.items.filter(({ cardId }) => cardId !== attempt.cardId)
          : this.state.items.flatMap((item) => {
              if (item.cardId !== attempt.cardId || favoriteResult === null) return [item];
              if (this.state.query.primary === 'FAVORITE' && !favoriteResult.favorite) return [];
              return [
                { ...item, favorite: favoriteResult.favorite, revision: favoriteResult.revision },
              ];
            });
      // The confirmed receipt contains the new heart and revision. Keep the loaded
      // pages and image subscriptions instead of reloading them after every tap.
      const reconcileFavorite = <Page extends ClientLibraryResponse>(page: Page | null): Page | null => {
        if (page === null || favoriteResult === null || stale) return page;
        const removedFromFavorites = page.query.favoriteOnly && current?.favorite === true &&
          !favoriteResult.favorite;
        const countKey = current?.executionStatus === 'VISITED' ? 'visited'
          : current?.executionStatus === 'THIS_WEEK' ? 'thisWeek' : 'pending';
        return {
          ...page,
          items: page.items.flatMap(item => {
            if (item.cardId !== attempt.cardId) return [item];
            if (page.query.favoriteOnly && !favoriteResult.favorite) return [];
            return [{ ...item, favorite: favoriteResult.favorite, revision: favoriteResult.revision }];
          }),
          counts: removedFromFavorites ? {
            ...page.counts,
            total: Math.max(0, page.counts.total - 1),
            [countKey]: Math.max(0, page.counts[countKey] - 1),
          } : page.counts,
        };
      };
      const removed = attempt.action === 'remove' && !stale;
      let response = reconcileFavorite(this.state.response);
      if (removed) {
        this.firstPage = null;
        if (response !== null && current !== undefined) {
          const countKey = current.executionStatus === 'VISITED' ? 'visited'
            : current.executionStatus === 'THIS_WEEK' ? 'thisWeek' : 'pending';
          const reconcileRemoval = <Page extends ClientLibraryResponse>(page: Page): Page => {
            return {
              ...page,
              items: page.items.filter(({ cardId }) => cardId !== attempt.cardId),
              library: { ...page.library, activeTotal: Math.max(0, page.library.activeTotal - 1) },
              counts: {
                ...page.counts,
                total: Math.max(0, page.counts.total - 1),
                [countKey]: Math.max(0, page.counts[countKey] - 1),
              },
            };
          };
          response = reconcileRemoval(response);
        }
      } else {
        this.firstPage = reconcileFavorite(this.firstPage);
      }
      this.publish({
        ...this.state,
        items,
        response,
        pendingCardIds: without(this.state.pendingCardIds, attempt.cardId),
        optimisticFavorites: this.withoutOptimisticFavorite(attempt.cardId),
        frozenMutations: this.state.frozenMutations.filter(
          (candidate) => candidate.cardId !== attempt.cardId,
        ),
        authRecoveries: withoutAuthRecovery(
          this.state.authRecoveries,
          ({ target }) => target.kind === 'mutation' && target.attempt.cardId === attempt.cardId,
        ),
        sheet: attempt.action === 'remove' ? null : this.state.sheet,
        keywords: attempt.action === 'remove' ? 'idle' : this.state.keywords,
        notice: {
          id: noticeId,
          tone: stale ? 'neutral' : 'success',
          message: stale
            ? '최신 상태를 유지했어요.'
            : attempt.action === 'remove'
              ? '보관함에서 삭제했어요.'
              : attempt.favorite
                ? '찜했어요.'
                : '찜을 해제했어요.',
        },
      });
      if (attempt.action === 'remove') await this.loadFirst(true);
      return;
    }
    const unavailable =
      result.kind === 'transport' && result.outcomeUnknown
        ? true
        : result.kind === 'problem' &&
          result.problem.code === 'SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE';
    const notFound =
      result.kind === 'problem' && result.problem.code === 'SAVED_PLACE_LIBRARY_NOT_FOUND';
    const conflict =
      result.kind === 'problem' && result.problem.code === 'SAVED_PLACE_LIBRARY_REVISION_CONFLICT';
    const idempotencyConflict =
      result.kind === 'problem' &&
      result.problem.code === 'SAVED_PLACE_LIBRARY_IDEMPOTENCY_CONFLICT';
    const typedAuth =
      result.kind === 'auth' && result.projection.result !== 'auto-auth-once'
        ? result.projection
        : null;
    const frozen = unavailable || typedAuth !== null;
    const authTarget = Object.freeze({ kind: 'mutation' as const, attempt });
    this.publish({
      ...this.state,
      pendingCardIds: without(this.state.pendingCardIds, attempt.cardId),
      optimisticFavorites: this.withoutOptimisticFavorite(attempt.cardId),
      frozenMutations: frozen
        ? [
            ...this.state.frozenMutations.filter(
              (candidate) => candidate.cardId !== attempt.cardId,
            ),
            attempt,
          ]
        : this.state.frozenMutations.filter((candidate) => candidate.cardId !== attempt.cardId),
      authRecoveries:
        typedAuth === null
          ? withoutAuthRecovery(
              this.state.authRecoveries,
              ({ target }) =>
                target.kind === 'mutation' && target.attempt.cardId === attempt.cardId,
            )
          : withAuthRecovery(this.state.authRecoveries, typedAuth, authTarget),
      items: notFound
        ? this.state.items.filter(({ cardId }) => cardId !== attempt.cardId)
        : this.state.items,
      sheet: notFound ? null : this.state.sheet,
      keywords: notFound ? 'idle' : this.state.keywords,
      notice: {
        id: noticeId,
        tone: frozen ? 'neutral' : 'error',
        message:
          typedAuth !== null
            ? typedAuth.result === 'auth-required'
              ? '인증을 마친 뒤 처리 결과를 확인해 주세요.'
              : typedAuth.result === 'retryable' && typedAuth.action === 'confirm-session'
                ? '세션 확인 후 처리 결과를 다시 확인해 주세요.'
                : typedAuth.result === 'retryable'
                  ? '잠시 후 처리 결과를 다시 확인해 주세요.'
                  : '이 요청의 인증 상태를 확인할 수 없어요.'
            : unavailable
              ? '결과를 확인하지 못했어요.'
              : notFound
                ? '이미 보관함에서 제거된 장소예요.'
                : conflict
                  ? '목록이 변경되어 최신 상태를 불러왔어요.'
                  : idempotencyConflict
                    ? '같은 요청을 다시 사용할 수 없어요.'
                    : '요청을 완료하지 못했어요.',
      },
    });
    if (conflict || notFound) await this.loadFirst(true);
  }

  activateAuthRecovery(key: string): void {
    const recovery = this.state.authRecoveries.find((candidate) => candidate.key === key);
    if (recovery === undefined || recovery.projection.result === 'terminal') return;
    if (recovery.projection.result === 'auth-required') {
      void this.port.requestAuthHandoff(recovery.projection.action, this.principalEpoch);
      return;
    }
    if (
      recovery.projection.retryNotBeforeEpochMs !== null &&
      this.port.now() < recovery.projection.retryNotBeforeEpochMs
    ) {
      this.publish({
        ...this.state,
        notice: {
          id: ++this.noticeGeneration,
          tone: 'neutral',
          message: '잠시 후 다시 시도해 주세요.',
        },
      });
      return;
    }
    if (recovery.projection.action === 'confirm-session') {
      void this.confirmAuthRecovery(recovery);
      return;
    }
    this.replayAuthRecovery(recovery);
  }

  private async confirmAuthRecovery(recovery: NativeArchiveAuthRecovery): Promise<void> {
    if (this.confirmingAuthRecoveryKeys.has(recovery.key) || this.disposed) return;
    this.confirmingAuthRecoveryKeys.add(recovery.key);
    try {
      const confirmed = await this.port.confirmSession(this.principalEpoch);
      if (!confirmed || this.disposed || !this.visible) return;
      const current = this.state.authRecoveries.find(({ key }) => key === recovery.key);
      if (current !== recovery) return;
      this.publish({
        ...this.state,
        authRecoveries: this.state.authRecoveries.map((candidate) =>
          candidate === recovery
            ? Object.freeze({
                ...candidate,
                projection: Object.freeze({
                  result: 'retryable' as const,
                  cleanup: recovery.projection.cleanup,
                  action: 'retry' as const,
                  retryNotBeforeEpochMs: null,
                }),
              })
            : candidate,
        ),
      });
    } finally {
      this.confirmingAuthRecoveryKeys.delete(recovery.key);
    }
  }

  private replayAuthRecovery(recovery: NativeArchiveAuthRecovery): void {
    if (!this.visible || this.disposed) return;
    this.publish({
      ...this.state,
      authRecoveries: this.state.authRecoveries.filter(({ key }) => key !== recovery.key),
    });
    switch (recovery.target.kind) {
      case 'initial':
        void this.loadFirst(recovery.target.retain, recovery.target.query);
        return;
      case 'append':
        if (
          sameQuery(this.state.query, recovery.target.query) &&
          this.state.response?.page.nextCursor === recovery.target.cursor
        ) {
          void this.append();
        }
        return;
      case 'keywords':
        if (
          this.state.sheet?.kind === 'keywords' &&
          this.state.sheet.cardId === recovery.target.cardId
        ) {
          void this.openKeywords(recovery.target.cardId);
        }
        return;
      case 'mutation':
        void this.runMutation(recovery.target.attempt);
        return;
    }
  }

  clearNotice(id: number): void {
    if (this.state.notice?.id === id) this.publish({ ...this.state, notice: null });
  }
}
