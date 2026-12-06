import { myHomeDay, myHomeServerNow } from './quest-time';
import { QueryClient } from '@tanstack/react-query';
import type { ClientRecentVisitsResponse as SavedPlaceRecentVisitsResponse } from '@pinpop/shared';
import {
  MY_HOME_CATALOG_VERSION,
  getMyHomeSelectedItemIds,
  restoreMyHomeDraft,
  transitionMyHomeDraft,
  parseMyHomeCustomizationResponse,
  type MyHomeSelection,
  type MyHomeCustomization,
  type MyHomeDraftAction,
  type MyHomeItemId,
} from '@pinpop/shared/my-home-customization';
import {
  parseCurrentPeriodMyHomeState,
  parseHistoricalMyHomeTerminal,
  type MyHomeReceiptContext,
  parseMyHomeCatalog,
  parseMyHomeError,
  myHomeRetryIdentity,
  parseMyHomeAttendanceResponse,
  parseMyHomePurchaseResponse,
  parseMyHomeQuestClaimResponse,
  type MyHomeState,
  type MyHomeError,
  type MyHomeOffer,
  type MyHomeQuest,
  type MyHomePurchaseRequest,
  type MyHomeQuestClaimRequest,
} from '@pinpop/shared/my-home-economy';

export type HomeWireRequest = Readonly<{
  method: 'GET' | 'PUT' | 'POST';
  path: '' | '/catalog' | '/customization' | '/attendance' | '/purchases' | '/quest-claims';
  body?: string;
}>;
export type HomeWireResponse =
  | Readonly<{ kind: 'response'; status: number; bytes: Uint8Array }>
  | Readonly<{ kind: 'transport' | 'auth-required' }>;
export type HomeRecentVisitsResult =
  | Readonly<{ kind: 'success'; value: SavedPlaceRecentVisitsResponse }>
  | Readonly<{ kind: 'error' | 'unavailable'; clearPlaces?: true }>;
export interface MyHomePort {
  request(request: HomeWireRequest, signal: AbortSignal): Promise<HomeWireResponse>;
  newId(): Promise<string>;
  currentEpoch(): number;
  readRecentVisits(signal: AbortSignal): Promise<HomeRecentVisitsResult>;
  readCounts(signal: AbortSignal): Promise<Readonly<{ saved: number; visited: number }> | null>;
}
export type HomePage =
  'home' | 'avatar' | 'room' | 'shop' | 'quests' | 'notifications' | 'visits' | 'settings';
interface FrozenMutation {
  readonly operation: 'save' | 'purchase' | 'claim' | 'attendance';
  readonly receiptContext: MyHomeReceiptContext;
  readonly wire: HomeWireRequest;
  readonly requestId: string;
  readonly purchase?: MyHomePurchaseRequest;
  readonly claim?: MyHomeQuestClaimRequest;
}
export interface MyHomeSnapshot {
  readonly page: HomePage;
  readonly home: MyHomeState | null;
  readonly offers: readonly MyHomeOffer[];
  readonly phase: 'loading' | 'ready' | 'unavailable' | 'error';
  readonly refreshFailed: boolean;
  readonly invalidResponse: boolean;
  readonly draft: MyHomeSelection | null;
  readonly editorBase: MyHomeCustomization | null;
  readonly conflictRevision: number | null;
  readonly tryOnRestore: MyHomeSelection | null;
  readonly purchaseConfirmation: MyHomeItemId | null;
  readonly mutation: 'idle' | 'pending' | 'retry';
  readonly mutationOperation: FrozenMutation['operation'] | null;
  readonly waitingOperation: FrozenMutation['operation'] | null;
  readonly error: MyHomeError | null;
  readonly message: string | null;
  readonly messageRevision: number;
  readonly confirmedItem: MyHomeItemId | null;
  readonly confirmedCharge: number | null;
  readonly recentVisits: SavedPlaceRecentVisitsResponse | null;
  readonly recentVisitsPhase: 'loading' | 'ready' | 'error' | 'unavailable';
  readonly countsPhase: 'loading' | 'ready' | 'error';
  readonly counts: Readonly<{ saved: number; visited: number }> | null;
}
const initial = (): MyHomeSnapshot => ({
  page: 'home',
  home: null,
  offers: [],
  phase: 'loading',
  refreshFailed: false,
  invalidResponse: false,
  draft: null,
  editorBase: null,
  conflictRevision: null,
  tryOnRestore: null,
  purchaseConfirmation: null,
  mutation: 'idle',
  mutationOperation: null,
  waitingOperation: null,
  error: null,
  message: null,
  messageRevision: 0,
  confirmedItem: null,
  confirmedCharge: null,
  recentVisits: null,
  recentVisitsPhase: 'loading',
  countsPhase: 'loading',
  counts: null,
});
const same = (a: MyHomeSelection, b: MyHomeSelection) => JSON.stringify(a) === JSON.stringify(b);
export const myHomeEnabled = (value: unknown) => value === '1';

/** One memory-only owner lineage. Receipt snapshots never replace the live query result. */
export class NativeMyHomeController {
  clearPlaceProjection(): void {
    this.activityGeneration++;
    this.activityRead?.abort();
    this.activityRead = null;
    this.activityPromise = null;
    this.publish({
      recentVisits: null,
      recentVisitsPhase: 'unavailable',
      counts: null,
      countsPhase: 'error',
    });
  }

  private state = initial();
  private clockAnchor: {serverTime: string; started: number} | null = null;
  private clockFloor = Number.NaN;
  private rolloverReadDay: string | null = null;
  /** One advancing clock for all pages in this owner lineage. */
  serverNow(): number {
    const value = myHomeServerNow(this.clockAnchor?.serverTime, this.clockAnchor?.started ?? Number.NaN, performance.now());
    if (!Number.isFinite(value)) return Number.NaN;
    this.clockFloor = Math.max(value, Number.isFinite(this.clockFloor) ? this.clockFloor : value);
    return this.clockFloor;
  }
  refreshCurrentQuestPeriod(): void {
    const now = this.serverNow();
    if (!this.owns() || !this.state.home || !Number.isFinite(now) || this.state.mutation === 'pending') return;
    const day = myHomeDay(new Date(now).toISOString());
    if (myHomeDay(this.state.home.serverTime) === day || this.rolloverReadDay === day) return;
    this.rolloverReadDay = day;
    void this.refresh(false);
  }
  private readonly listeners = new Set<() => void>();
  private readonly queries = new QueryClient({
    defaultOptions: { queries: { retry: false, gcTime: 0 } },
  });
  private read: AbortController | null = null;
  private write: AbortController | null = null;
  private activityRead: AbortController | null = null;
  private activityGeneration = 0;
  private activityPromise: Promise<void> | null = null;
  private frozen: FrozenMutation | null = null;
  // Strict no-effect refusals keep their identity without blocking recovery purchases or Save.
  private readonly waiting: FrozenMutation[] = [];
  private generation = 0;
  private preparation = 0;
  private active = false;
  private attendanceNeeded = false;
  private attendanceCompletedDay: string | null = null;
  private disposed = false;
  private readonly confirmedOwned = new Set<MyHomeItemId>();
  private shopReturnPage: 'avatar' | 'room' | null = null;
  constructor(
    readonly epoch: number,
    private port: MyHomePort,
  ) {}
  snapshot = () => this.state;
  subscribe = (fn: () => void) => {
    this.listeners.add(fn);
    return () => {
      this.listeners.delete(fn);
    };
  };
  updatePort(port: MyHomePort) {
    this.port = port;
  }
  private owns(signal?: AbortSignal) {
    return (
      !this.disposed && this.active && !signal?.aborted && this.port.currentEpoch() === this.epoch
    );
  }
  private publish(patch: Partial<MyHomeSnapshot>) {
    if (this.disposed) return;
    if (patch.home && patch.home !== this.state.home) {
      this.serverNow(); // Advance the old anchor before accepting a delayed response.
      this.clockAnchor = {serverTime: patch.home.serverTime, started: performance.now()};
    }
    this.state = {
      ...this.state,
      ...patch,
      messageRevision: this.state.messageRevision + (patch.message ? 1 : 0),
    };
    this.listeners.forEach((fn) => fn());
  }
  async activate(active: boolean) {
    if (this.active === active || this.disposed) return;
    this.active = active;
    if (!active) {
      this.preparation++;
      this.generation++;
      this.read?.abort();
      this.activityRead?.abort();
      this.activityGeneration++;
      this.write?.abort();
      void this.queries.cancelQueries();
      if (this.frozen)
        this.publish({
          mutation: 'retry',
          message: '결과가 확인되지 않았어요. 같은 요청으로 다시 확인해 주세요.',
        });
      else this.publish({ mutation: 'idle', mutationOperation: null });
      return;
    }
    this.attendanceNeeded = this.frozen?.operation !== 'attendance' && !this.waiting.length;
    await this.refresh();
  }
  async refresh(includeActivity = true) {
    if (!this.owns() || this.state.mutation === 'pending') return;
    const activity = includeActivity ? this.refreshActivity() : Promise.resolve();
    this.read?.abort();
    const read = new AbortController();
    this.read = read;
    const generation = ++this.generation;
    const valid = () =>
      this.owns(read.signal) && this.read === read && this.generation === generation;
    if (!this.state.home) this.publish({ phase: 'loading' });
    await this.queries.cancelQueries();
    if (!valid()) return;
    try {
      const fetchBytes = async (path: '' | '/catalog') => {
        for (let attempt = 0; attempt < 2; attempt++) {
          const result = await this.port.request({ method: 'GET', path }, read.signal);
          if (!valid()) throw new Error('Stale private request');
          if (result.kind === 'auth-required') throw new HomeReadFailure('auth');
          if (result.kind === 'response') {
            if (result.status === 200) return result.bytes;
            if (result.status === 503) throw new HomeReadFailure('unavailable');
            throw new HomeReadFailure('invalid');
          }
        }
        throw new HomeReadFailure('transport');
      };
      const catalog = await this.queries.fetchQuery({
        queryKey: ['catalog', this.epoch],
        queryFn: async () => {
          try {
            return parseMyHomeCatalog(await fetchBytes('/catalog'));
          } catch (error) {
            if (error instanceof HomeReadFailure) throw error;
            throw new HomeReadFailure('invalid');
          }
        },
        staleTime: Infinity,
      });
      // Initial GET plus at most three backlog refreshes; balance-cap waiting never polls.
      for (let refresh = 0; refresh <= 3; refresh++) {
        const home = await this.queries.fetchQuery({
          queryKey: ['home', this.epoch],
          queryFn: async () => {
            try {
              return parseCurrentPeriodMyHomeState(await fetchBytes(''));
            } catch (error) {
              if (error instanceof HomeReadFailure) throw error;
              throw new HomeReadFailure('invalid');
            }
          },
          staleTime: 0,
        });
        if (!valid()) return;
        this.publish({
          home,
          offers: catalog.offers,
          phase: 'ready',
          refreshFailed: false,
          invalidResponse: false,
        });
        if (home.syncPendingReason !== 'BACKLOG') break;
      }
      if (
        valid() &&
        this.attendanceNeeded &&
        this.state.home?.syncPendingReason === 'NONE' &&
        !this.frozen &&
        !this.waiting.length
      ) {
        this.attendanceNeeded = false;
        if (this.attendanceCompletedDay !== this.serverDay(this.state.home.serverTime))
          await this.attend();
      }
    } catch (error) {
      if (!valid()) return;
      const failure = error instanceof HomeReadFailure ? error.reason : 'transport';
      this.publish({
        phase: failure === 'unavailable' || failure === 'auth' ? 'unavailable' : 'error',
        ...(failure === 'unavailable' || failure === 'auth' ? { page: 'home' as const } : {}),
        refreshFailed: true,
        // A network failure cannot prove an unsupported state became supported.
        invalidResponse: this.state.invalidResponse || failure === 'invalid',
      });
    } finally {
      await activity;
    }
  }
  /** One bounded pair of reads per activity refresh; independent of wallet/read failures. */
  refreshActivity(force = false): Promise<void> {
    if (!this.owns()) return Promise.resolve();
    if (!force && this.activityPromise && !this.activityRead?.signal.aborted)
      return this.activityPromise;
    this.activityRead?.abort();
    const read = new AbortController();
    this.activityRead = read;
    const generation = ++this.activityGeneration;
    const valid = () => this.owns(read.signal) && this.activityGeneration === generation;
    this.publish({ recentVisitsPhase: 'loading', countsPhase: 'loading' });
    const counts = async () => {
      try {
        const value = await this.port.readCounts(read.signal);
        if (valid())
          this.publish(value ? { counts: value, countsPhase: 'ready' } : { countsPhase: 'error' });
      } catch {
        if (valid()) this.publish({ countsPhase: 'error' });
      }
    };
    const recent = async () => {
      try {
        const result = await this.port.readRecentVisits(read.signal);
        if (!valid()) return;
        this.publish(
          result.kind === 'success'
            ? { recentVisits: result.value, recentVisitsPhase: 'ready' }
            : {
                recentVisitsPhase: result.kind,
                ...(result.clearPlaces ? { recentVisits: null } : {}),
              },
        );
      } catch {
        if (valid()) this.publish({ recentVisitsPhase: 'error' });
      }
    };
    const task = Promise.all([counts(), recent()])
      .then(() => undefined)
      .finally(() => {
        if (this.activityGeneration === generation) this.activityPromise = null;
      });
    this.activityPromise = task;
    return task;
  }
  open(page: HomePage) {
    if (!this.owns() || this.state.mutation !== 'idle') return;
    const home = this.state.home;
    if (page === 'shop' && this.state.page !== 'quests') {
      this.shopReturnPage =
        this.state.page === 'avatar' || this.state.page === 'room' ? this.state.page : null;
    }
    if ((page === 'avatar' || page === 'room') && home && !this.state.invalidResponse) {
      // Catalog tabs share one edit. Only entry from outside the editor takes a snapshot.
      if (
        (this.state.page === 'avatar' || this.state.page === 'room') &&
        this.state.draft &&
        this.state.editorBase
      ) {
        this.publish({ page });
        return;
      }
      this.publish({
        page,
        editorBase: home.customization,
        draft: restoreMyHomeDraft(home.customization.selection),
        tryOnRestore: null,
        error: null,
        message: null,
        confirmedItem: null,
      });
    } else this.publish({ page, error: null, message: null });
  }
  hasConflict() {
    return (
      this.state.conflictRevision !== null &&
      !!this.state.editorBase &&
      this.state.editorBase.revision < this.state.conflictRevision
    );
  }
  dirty() {
    return (
      !!this.state.draft &&
      !!this.state.editorBase &&
      !same(this.state.draft, this.state.editorBase.selection)
    );
  }
  owned(id: MyHomeItemId) {
    return this.state.home?.ownedItemIds.includes(id) === true || this.confirmedOwned.has(id);
  }
  draftOwned() {
    return (
      !!this.state.draft && getMyHomeSelectedItemIds(this.state.draft).every((id) => this.owned(id))
    );
  }
  select(action: MyHomeDraftAction) {
    if (!this.state.draft || this.state.mutation !== 'idle' || this.state.invalidResponse) return;
    // A single temporary item sits on top of the owned edit. Subsequent taps replace
    // that item without accumulating unowned choices or requiring a Close step.
    const ownedDraft = this.state.tryOnRestore ?? this.state.draft;
    const transition = transitionMyHomeDraft(ownedDraft, action);
    const temporary = action.type === 'select' && !this.owned(action.itemId);
    if (same(this.state.draft, transition.selection) && (temporary || !this.state.tryOnRestore))
      return;
    if (temporary) {
      this.publish({
        tryOnRestore: restoreMyHomeDraft(ownedDraft),
        draft: transition.selection,
        message: null,
      });
    } else
      this.publish({
        draft: transition.selection,
        tryOnRestore: null,
        error: this.state.error?.code === 'REVISION_CONFLICT' ? this.state.error : null,
        message: this.state.error?.code === 'REVISION_CONFLICT' ? this.state.message : null,
      });
  }
  endTryOn() {
    if (!this.state.tryOnRestore || this.state.mutation !== 'idle') return;
    this.publish({
      draft: restoreMyHomeDraft(this.state.tryOnRestore),
      tryOnRestore: null,
      message: null,
    });
  }
  discard() {
    if (this.state.mutation !== 'idle') return;
    this.shopReturnPage = null;
    this.publish({
      page: 'home',
      draft: null,
      editorBase: null,
      tryOnRestore: null,
      error: null,
      message: null,
      confirmedItem: null,
      purchaseConfirmation: null,
    });
  }
  returnFromShop() {
    if (this.state.page !== 'shop' || !this.shopReturnPage || this.state.mutation !== 'idle')
      return false;
    const page = this.shopReturnPage;
    this.shopReturnPage = null;
    this.publish({
      page,
      // Purchase adds ownership; explicit Equip adds the purchased item to the edit.
      ...(this.state.confirmedItem && this.state.tryOnRestore
        ? { draft: restoreMyHomeDraft(this.state.tryOnRestore), tryOnRestore: null }
        : {}),
      confirmedItem: null,
      purchaseConfirmation: null,
      message: null,
    });
    return true;
  }
  shopReturnTarget() {
    return this.state.page === 'shop' ? this.shopReturnPage : null;
  }
  continueShopping() {
    if (this.state.mutation === 'idle')
      this.publish({
        ...(this.state.confirmedItem && this.state.tryOnRestore
          ? { draft: restoreMyHomeDraft(this.state.tryOnRestore), tryOnRestore: null }
          : {}),
        confirmedItem: null,
        confirmedCharge: null,
        message: null,
      });
  }
  async loadLatest() {
    if (this.state.mutation !== 'idle') return;
    await this.refresh();
    if (!this.owns() || !this.state.home || this.state.refreshFailed) return;
    this.publish({
      editorBase: this.state.home.customization,
      draft: restoreMyHomeDraft(this.state.home.customization.selection),
      tryOnRestore: null,
      conflictRevision: null,
      error: null,
      message: null,
    });
  }
  confirmPurchase(id: MyHomeItemId | null) {
    if (this.state.mutation === 'idle') this.publish({ purchaseConfirmation: id });
  }
  canPurchase() {
    return (
      this.owns() &&
      this.state.phase === 'ready' &&
      !this.state.refreshFailed &&
      this.state.home?.syncPendingReason !== 'BACKLOG' &&
      !this.state.invalidResponse &&
      !this.waiting.some((request) => request.operation === 'purchase') &&
      this.state.mutation === 'idle'
    );
  }
  equipConfirmed() {
    const id = this.state.confirmedItem;
    if (id) this.equipOwned(id);
  }
  equipOwned(id: MyHomeItemId) {
    if (
      !this.owns() ||
      !this.owned(id) ||
      !this.state.home ||
      this.state.mutation !== 'idle' ||
      this.state.invalidResponse
    )
      return;
    const selection =
      this.state.tryOnRestore ?? this.state.draft ?? this.state.home.customization.selection;
    const page = id.startsWith('body.') || id.startsWith('outfit.') ? 'avatar' : 'room';
    this.shopReturnPage = null;
    this.publish({
      page,
      editorBase: this.state.editorBase ?? this.state.home.customization,
      draft: transitionMyHomeDraft(selection, { type: 'select', itemId: id }).selection,
      tryOnRestore: null,
      confirmedItem: null,
      message: this.state.error?.code === 'REVISION_CONFLICT' ? this.state.message : null,
      error: this.state.error?.code === 'REVISION_CONFLICT' ? this.state.error : null,
    });
  }
  async save(previewReady: boolean, preparedSelection?: MyHomeSelection) {
    if (
      !previewReady ||
      (preparedSelection !== undefined &&
        !!this.state.draft &&
        !same(preparedSelection, this.state.draft)) ||
      !this.dirty() ||
      !this.draftOwned() ||
      this.state.tryOnRestore ||
      this.hasConflict() ||
      this.state.invalidResponse ||
      !this.state.editorBase ||
      !this.state.draft ||
      this.state.mutation !== 'idle'
    )
      return;
    await this.begin('save', '/customization', 'PUT', {
      catalogVersion: MY_HOME_CATALOG_VERSION,
      expectedRevision: this.state.editorBase.revision,
      selection: restoreMyHomeDraft(this.state.draft),
    });
  }
  async purchase(id: MyHomeItemId) {
    if (!this.canPurchase()) return;
    const offer = this.state.offers.find((item) => item.itemId === id);
    if (
      !offer?.purchasable ||
      this.owned(id) ||
      !this.state.home ||
      offer.price > this.state.home.wallet.balance
    )
      return;
    this.publish({ purchaseConfirmation: null });
    await this.begin('purchase', '/purchases', 'POST', {
      itemId: id,
      catalogVersion: MY_HOME_CATALOG_VERSION,
      offerVersion: offer.offerVersion,
      expectedPrice: offer.price,
    });
  }
  async claim(quest: MyHomeQuest) {
    if (
      !this.owns() ||
      this.state.mutation !== 'idle' ||
      this.waiting.length > 0 ||
      quest.status !== 'CLAIMABLE' ||
      this.state.home?.syncPendingReason !== 'NONE' ||
      this.state.refreshFailed
    )
      return;
    await this.begin('claim', '/quest-claims', 'POST', {
      questId: quest.questId,
      periodKey: quest.periodKey,
      economyVersion: this.state.home.economyVersion,
    });
  }
  private serverDay(serverTime: string) {
    return new Date(Date.parse(serverTime) + 9 * 60 * 60 * 1000).toISOString().slice(0, 10);
  }
  private async attend() {
    await this.begin('attendance', '/attendance', 'POST', {});
  }
  private async begin(
    operation: FrozenMutation['operation'],
    path: HomeWireRequest['path'],
    method: 'POST' | 'PUT',
    input: object,
  ) {
    if (
      !this.owns() ||
      this.state.mutation !== 'idle' ||
      this.frozen ||
      (this.waiting.length > 0 &&
        operation !== 'save' &&
        (operation !== 'purchase' ||
          this.waiting.some((request) => request.operation === 'purchase')))
    )
      return;
    this.publish({ mutation: 'pending', mutationOperation: operation, error: null, message: null });
    const epoch = this.epoch;
    const preparation = ++this.preparation;
    let requestId: string;
    try {
      requestId = (await this.port.newId()).toLowerCase();
    } catch {
      if (this.owns() && preparation === this.preparation)
        this.publish({
          mutation: 'idle',
          mutationOperation: null,
          message: '요청을 준비하지 못했어요. 다시 시도해 주세요.',
        });
      return;
    }
    if (!this.owns() || epoch !== this.port.currentEpoch() || preparation !== this.preparation)
      return;
    const body = Object.freeze({ requestId, ...input });
    this.frozen = {
      operation,
      requestId,
      receiptContext: Object.freeze({
        catalogVersion: this.state.home?.catalogVersion ?? MY_HOME_CATALOG_VERSION,
        operation: (
          {
            save: 'CUSTOMIZATION',
            purchase: 'PURCHASE',
            claim: 'QUEST_CLAIM',
            attendance: 'ATTENDANCE',
          } as const
        )[operation],
        request: body,
      }),
      wire: Object.freeze({ method, path, body: JSON.stringify(body) }),
      ...(operation === 'purchase' ? { purchase: body as MyHomePurchaseRequest } : {}),
      ...(operation === 'claim' ? { claim: body as MyHomeQuestClaimRequest } : {}),
    };
    await this.dispatch();
  }
  retry = async () => {
    if (
      this.state.mutation === 'idle' &&
      !this.frozen &&
      this.waiting.length &&
      !this.state.invalidResponse
    ) {
      this.frozen = this.waiting.shift()!;
      this.publish({
        mutation: 'retry',
        mutationOperation: this.frozen.operation,
        waitingOperation: this.waiting[0]?.operation ?? null,
      });
    }
    if (this.state.mutation === 'retry' && this.frozen) await this.dispatch();
  };
  private async dispatch() {
    const attempt = this.frozen;
    if (!attempt || !this.owns()) return;
    this.write?.abort();
    this.read?.abort();
    const write = new AbortController();
    this.write = write;
    this.publish({ mutation: 'pending', message: null });
    try {
      const result = await this.port.request(attempt.wire, write.signal).catch(() => {
        throw new UnconfirmedMutation();
      });
      if (!this.owns(write.signal) || this.frozen !== attempt) return;
      if (result.kind !== 'response' || result.status >= 500) throw new UnconfirmedMutation();
      if (result.status !== 200) {
        const error = parseMyHomeError(result.status, result.bytes);
        const retry = myHomeRetryIdentity(error.code) === 'SAME_FROZEN_REQUEST';
        const deferred = error.code === 'BALANCE_LIMIT' || error.code === 'ACTIVITY_SYNC_PENDING';
        if (deferred) this.waiting.push(attempt);
        if (!retry || deferred) this.frozen = null;
        this.publish({
          mutation: retry && !deferred ? 'retry' : 'idle',
          mutationOperation: this.frozen?.operation ?? null,
          waitingOperation: this.waiting[0]?.operation ?? null,
          ...(error.code === 'CATALOG_VERSION_UNSUPPORTED'
            ? { invalidResponse: true, refreshFailed: true }
            : {}),
          error,
          conflictRevision:
            error.code === 'REVISION_CONFLICT'
              ? error.currentCustomization.revision
              : this.state.conflictRevision,
          message:
            error.code === 'CATALOG_VERSION_UNSUPPORTED'
              ? '이 앱에서 지원하지 않는 아이템 버전이에요. 마지막 모습을 유지해요. 앱을 업데이트하고 최신 상태를 확인해 주세요.'
              : error.code === 'REVISION_CONFLICT'
                ? '다른 기기에서 모습이 바뀌었어요. 최신 모습을 불러오거나 미리보기를 계속하세요.'
                : error.code === 'OFFER_CHANGED'
                  ? '가격이 바뀌었어요. 현재 가격을 확인한 뒤 새로 구매해 주세요.'
                  : error.code === 'IDEMPOTENCY_KEY_REUSED'
                    ? '이미 사용된 요청이에요. 내용을 확인한 뒤 새 요청으로 시도해 주세요.'
                    : error.code === 'BALANCE_LIMIT'
                      ? '도토리 보관 한도에 도달했어요. 상점에서 아이템을 구매해 주세요.'
                      : error.code === 'ACTIVITY_SYNC_PENDING'
                        ? '활동 보상을 정리하고 있어요. 최신 상태를 확인한 뒤 같은 요청으로 다시 시도해 주세요.'
                        : '요청을 완료하지 못했어요. 최신 상태와 내용을 확인해 주세요.',
        });
        // No automatic monetary retry, and no normalization PUT.
        return;
      }
      let message: string | null;
      // Older contracts' terminal results use their frozen reader; current state comes from a fresh GET.
      if (['my-home-v1', 'my-home-v2', 'my-home-v3'].includes(attempt.receiptContext.catalogVersion)) {
        const terminal = parseHistoricalMyHomeTerminal(result.bytes, attempt.receiptContext);
        this.frozen = null;
        this.publish({
          mutation: 'idle',
          mutationOperation: null,
          error: null,
          ...(attempt.operation === 'save'
            ? ({ page: 'home', draft: null, editorBase: null, tryOnRestore: null } as const)
            : {}),
          confirmedItem: null,
          confirmedCharge: null,
          message:
            terminal.outcome === 'SAVED'
              ? '새로운 모습으로 저장했어요.'
              : '이전 요청의 완료를 확인했어요. 최신 보유함을 확인해 주세요.',
        });
        // Terminal success is final. A historical home/inventory never enters the v4 state cache.
        await this.refresh(false);
        return;
      }
      if (attempt.operation === 'save') {
        const saved = parseMyHomeCustomizationResponse(result.bytes, attempt.requestId);
        if (!getMyHomeSelectedItemIds(saved.customization.selection).every((id) => this.owned(id)))
          throw new Error('Invalid saved ownership');
        message = '새로운 모습으로 저장했어요.';
        this.publish({ page: 'home', draft: null, editorBase: null, tryOnRestore: null });
      } else if (attempt.operation === 'purchase') {
        const bought = parseMyHomePurchaseResponse(result.bytes, attempt.purchase!);
        const item = attempt.purchase!.itemId as MyHomeItemId;
        this.confirmedOwned.add(item);
        this.publish({ confirmedItem: item, confirmedCharge: bought.chargedAmount });
        message =
          bought.outcome === 'PURCHASED'
            ? '보유함에 추가됐어요. 착용은 별도로 저장해 주세요.'
            : '이미 보유한 아이템이에요. 도토리는 차감되지 않았어요.';
      } else if (attempt.operation === 'claim') {
        const claim = parseMyHomeQuestClaimResponse(result.bytes, attempt.claim!);
        message =
          claim.outcome === 'CLAIMED'
            ? `${claim.amount}도토리를 받았어요.`
            : '이미 받은 보상이에요. 추가 지급은 없어요.';
      } else {
        const attendance = parseMyHomeAttendanceResponse(result.bytes, attempt.requestId);
        this.attendanceCompletedDay = this.serverDay(attendance.home.serverTime);
        message = attendance.outcome === 'GRANTED' ? '오늘의 접속 보상 5도토리를 받았어요.' : null;
      }
      this.frozen = null;
      this.publish({ mutation: 'idle', mutationOperation: null, error: null, message });
      // The old receipt proves only the transaction outcome. GET owns current wallet/selection.
      await this.refresh(false);
    } catch (error) {
      if (!this.owns(write.signal) || this.frozen !== attempt) return;
      this.publish({
        mutation: 'retry',
        invalidResponse: this.state.invalidResponse || !(error instanceof UnconfirmedMutation),
        refreshFailed: this.state.refreshFailed || !(error instanceof UnconfirmedMutation),
        message:
          error instanceof UnconfirmedMutation
            ? '결과가 확인되지 않았어요. 같은 요청으로 다시 확인해 주세요.'
            : '앱에서 읽을 수 없는 응답이에요. 마지막 모습을 유지해요. 최신 상태를 확인하거나 앱을 업데이트해 주세요.',
      });
    }
  }
  returnHomeWithPending() {
    if (this.frozen) this.publish({ page: 'home' });
  }
  dispose() {
    if (this.disposed) return;
    this.active = false;
    this.read?.abort();
    this.activityRead?.abort();
    this.activityGeneration++;
    this.activityPromise = null;
    this.write?.abort();
    this.frozen = null;
    this.waiting.length = 0;
    this.confirmedOwned.clear();
    this.shopReturnPage = null;
    this.queries.clear();
    this.state = initial();
    this.listeners.forEach((fn) => fn());
    this.listeners.clear();
    this.disposed = true;
  }
}
class HomeReadFailure extends Error {
  constructor(readonly reason: 'auth' | 'unavailable' | 'invalid' | 'transport') {
    super('Private home read failed');
  }
}

class UnconfirmedMutation extends Error {}
