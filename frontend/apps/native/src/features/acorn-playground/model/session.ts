import type { LeagueCelebration, PlaygroundState } from '@pinpop/shared/acorn-playground';
import { isUnavailable, PlaygroundClient, type PlaygroundFailure, type PlaygroundPort } from './client';
import { HubEntryRegistry, PlaygroundResetRegistry } from './registries';
import {
  sharedTenPendingStartStore,
  sharedTenSlotStore,
  TenPendingStartStore,
  TenSlotStore,
  type TenSlot,
} from './ten-slot';

export const PLAYGROUND_BUILDING_INDEX = 3;
/** 랭킹 간판 건물(우측 상단). 주간 리그 시트를 연다. */
export const RANKING_BUILDING_INDEX = 2;

export type PlaygroundPageId = 'hub' | 'scratch' | 'ten' | 'odd-even' | 'rankings' | 'celebration';
export type RankingTab = 'LEAGUE' | 'TEN' | 'RICH';
export type BuildingSheet = 'playground' | 'league';
/** Frozen requestIds of one Acorn Ten start and of that play's finish. */
export type TenStartIds = Readonly<{ requestId: string; finishRequestId: string }>;
/** A pending start older than the round plus the finish window cannot replay a live play. */
const PENDING_START_TTL_MS = 15 * 60_000;

export type PlaygroundSnapshot = Readonly<{
  /** Building CTA sheet over the village, or none. */
  sheet: BuildingSheet | null;
  /** A sheet opened at least once this epoch (the entry overlay mounts lazily). */
  sheetSeen: boolean;
  /** Pages covering the village, bottom first. Empty while the village shows. */
  pages: readonly PlaygroundPageId[];
  phase: 'idle' | 'loading' | 'ready' | 'unavailable' | 'error';
  data: PlaygroundState | null;
  /** Unavailable once in this owner epoch: both buildings only glow until the owner changes. */
  glowOnly: boolean;
  rulesOpen: boolean;
  rankingTab: RankingTab;
  celebration: LeagueCelebration | null;
}>;

export type PlaygroundSessionOptions = Readonly<{
  /** My Home client flag; off means building taps only glow. */
  myHomeEnabled: boolean;
  /** App composition refreshes My Home after any acorn movement. */
  onEconomyChanged?: () => void;
  slots?: TenSlotStore;
  pendingStarts?: TenPendingStartStore;
  now?: () => number;
}>;

const INITIAL: PlaygroundSnapshot = {
  sheet: null,
  sheetSeen: false,
  pages: [],
  phase: 'idle',
  data: null,
  glowOnly: false,
  rulesOpen: false,
  rankingTab: 'LEAGUE',
  celebration: null,
};

/**
 * One owner epoch of the playground: building sheet, page stack, the shared state GET,
 * Acorn Ten crash recovery and the weekly celebration. Late replies after an owner change,
 * logout or dispose are discarded by the client epoch fence.
 */
export class PlaygroundSession {
  readonly client: PlaygroundClient;
  readonly resets = new PlaygroundResetRegistry();
  readonly hubEntries = new HubEntryRegistry();
  readonly slots: TenSlotStore;
  private readonly pendingStarts: TenPendingStartStore;
  private value: PlaygroundSnapshot = INITIAL;
  private readonly listeners = new Set<() => void>();
  /** One controller per session: dispose aborts every request, and settled requests retain nothing. */
  private readonly abort = new AbortController();
  private disposed = false;
  private loadGeneration = 0;
  /** True while the Acorn Ten page owns the active play (no automatic finish). */
  private tenLive = false;
  private recovering = false;
  /** R21: requestIds of an Acorn Ten start whose outcome is unknown, reused by the next start. */
  private pendingTenStart: TenStartIds | null = null;
  /** The pending-start store could not be read: an accepted start may exist, so never mint new ids. */
  private pendingUnreadable = false;
  private readonly now: () => number;

  constructor(
    port: PlaygroundPort,
    epoch: number,
    private readonly options: PlaygroundSessionOptions,
  ) {
    this.client = new PlaygroundClient(port, epoch);
    // One store for every session: an old owner's slot removal is serialized before the next owner's writes.
    this.slots = options.slots ?? sharedTenSlotStore();
    this.pendingStarts = options.pendingStarts ?? sharedTenPendingStartStore();
    this.now = options.now ?? Date.now;
    this.resets.register(() => this.slots.clear());
    this.resets.register(() => this.pendingStarts.clear());
    this.hubEntries.register((state) => this.claimCelebration(state));
  }

  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  snapshot = () => this.value;
  private set(patch: Partial<PlaygroundSnapshot>) {
    if (this.disposed) return;
    this.value = { ...this.value, ...patch };
    this.listeners.forEach((listener) => listener());
  }
  signal(): AbortSignal {
    return this.abort.signal;
  }

  /** Village building target tapped (after its glow). Opens a CTA sheet when available; true when it did. */
  buildingPress(index: number): boolean {
    if (!this.options.myHomeEnabled || this.value.glowOnly || this.value.pages.length > 0) return false;
    if (this.value.sheet !== null) return false;
    if (index === PLAYGROUND_BUILDING_INDEX) this.set({ sheet: 'playground', sheetSeen: true });
    else if (index === RANKING_BUILDING_INDEX) this.set({ sheet: 'league', sheetSeen: true });
    else return false;
    return true;
  }
  closeSheet(): void {
    this.set({ sheet: null });
  }
  /** Sheet CTA: the playground hub, or the rankings league tab. */
  openFromSheet(): void {
    const sheet = this.value.sheet;
    if (!sheet) return;
    this.set({
      sheet: null,
      pages: sheet === 'playground' ? ['hub'] : ['rankings'],
      rankingTab: 'LEAGUE',
    });
    void this.refresh(true);
  }
  open(page: Exclude<PlaygroundPageId, 'hub'>, rankingTab?: RankingTab): void {
    if (this.value.pages.includes(page)) return;
    this.set({ pages: [...this.value.pages, page], ...(rankingTab ? { rankingTab } : {}) });
  }
  setRankingTab(tab: RankingTab): void {
    this.set({ rankingTab: tab });
  }
  /** Back from the top page; leaving the last page returns to the village. */
  back(): void {
    const pages = this.value.pages.slice(0, -1);
    this.set({ pages, rulesOpen: false });
    if (pages.at(-1) === 'hub') void this.refresh(false);
  }
  /** Return straight to the village (unavailable page, G7 "마을로 돌아가기"). */
  leave(): void {
    this.set({ pages: [], rulesOpen: false });
  }
  setRulesOpen(open: boolean): void {
    this.set({ rulesOpen: open });
  }
  setTenLive(live: boolean): void {
    this.tenLive = live;
  }

  /**
   * Shared state GET. The first one after the sheet CTA decides availability: a 503 or My
   * Home unavailable shows "놀이터 준비 중" and keeps both buildings glow-only for this epoch.
   */
  async refresh(entry: boolean): Promise<PlaygroundState | null> {
    const generation = ++this.loadGeneration;
    if (entry || this.value.data === null) this.set({ phase: 'loading' });
    const result = await this.client.state(this.signal());
    if (this.disposed || generation !== this.loadGeneration) return null;
    if (result.kind === 'stale') return null;
    if (result.kind !== 'ok') {
      this.fail(result);
      return null;
    }
    this.set({ phase: 'ready', data: result.value });
    // Entry hooks (the weekly celebration) run on every playground entry, whichever page it opens, and on hub returns.
    if (entry || this.value.pages.at(-1) === 'hub') this.hubEntries.enter(result.value);
    void this.recover(result.value);
    return result.value;
  }
  private fail(failure: PlaygroundFailure) {
    if (isUnavailable(failure)) this.set({ phase: 'unavailable', glowOnly: true, data: null });
    else if (this.value.data === null) this.set({ phase: 'error' });
  }
  /** Applies a fresh balance from a money-moving reply and tells My Home to refresh. */
  economyChanged(): void {
    this.options.onEconomyChanged?.();
  }
  /** Marks the playground unavailable after a monetary request answered 503. */
  markUnavailable(failure: PlaygroundFailure): boolean {
    if (!isUnavailable(failure)) return false;
    this.set({ phase: 'unavailable', glowOnly: true, data: null });
    return true;
  }

  private claimCelebration(state: PlaygroundState): boolean {
    const celebration = state.league?.celebration ?? null;
    if (!celebration || this.value.celebration?.weekKey === celebration.weekKey) return false;
    this.set({ celebration, pages: [...this.value.pages.filter((p) => p !== 'celebration'), 'celebration'] });
    return true;
  }
  /** Acknowledges the shown celebration once; the server stops returning it afterwards. */
  async acknowledgeCelebration(): Promise<void> {
    const celebration = this.value.celebration;
    this.set({ pages: this.value.pages.filter((page) => page !== 'celebration') });
    if (!celebration) return;
    const result = await this.client.acknowledgeCelebration(celebration.weekKey, this.signal());
    const acknowledged =
      result.kind === 'ok' || result.kind === 'stale' ||
      (result.kind === 'error' && result.error.kind === 'playground' && result.error.code === 'CELEBRATION_NOT_FOUND');
    // Suppress the week only after a confirmed ack; otherwise the next entry shows it again.
    if (!acknowledged && this.value.celebration?.weekKey === celebration.weekKey) this.set({ celebration: null });
  }

  /**
   * R9: a stored slot inside its deadline is resubmitted with the same requestId; an active
   * play without a slot is closed with no moves; a slot for another or finished play is dropped.
   */
  async recover(state: PlaygroundState): Promise<void> {
    if (this.tenLive || this.recovering) return;
    this.recovering = true;
    try {
      const loaded = await this.slots.load();
      // A failed read is not a confirmed absence: never close the play with empty moves on it.
      if (loaded === 'unreadable') return;
      const slot = loaded;
      const active = state.ten.activePlay;
      if (!active) {
        if (slot) {
          await this.slots.clear();
          await this.settlePendingPairedWith(slot);
        }
        return;
      }
      if (this.tenLive) return;
      const usable = slot && slot.playId === active.playId && Date.parse(slot.finishDeadline) > this.now();
      if (usable) await this.finishSlot(slot);
      else {
        if (slot) {
          await this.slots.clear();
          await this.settlePendingPairedWith(slot);
        }
        // An unknown start may have created this play: the next start replays it with the same requestId.
        if ((await this.loadPendingTenStart()) !== null) return;
        if (Date.parse(active.finishDeadline) <= this.now()) return;
        const finishRequestId = await this.client.newRequestId().catch(() => null);
        if (finishRequestId === null) return;
        await this.finishSlot({
          playId: active.playId,
          finishRequestId,
          startedAt: active.startedAt,
          finishDeadline: active.finishDeadline,
          moves: [],
        });
      }
    } finally {
      this.recovering = false;
    }
  }
  /**
   * R9 at launch and on foreground return: a stored slot inside its deadline is resubmitted with
   * the same requestId. Without a stored slot nothing is requested (R19: no playground call on entry).
   */
  async resumeStoredPlay(): Promise<void> {
    if (!this.options.myHomeEnabled || this.disposed || this.tenLive || this.recovering) return;
    this.recovering = true;
    try {
      // Learn about a start sent before a kill, so the Ten page can replay it even on the last daily play.
      if ((await this.loadPendingTenStart()) !== null) this.set({});
      const slot = await this.slots.load();
      if (slot === null || slot === 'unreadable' || this.tenLive) return;
      if (Date.parse(slot.finishDeadline) <= this.now()) {
        await this.slots.clear();
        await this.settlePendingPairedWith(slot);
      } else await this.finishSlot(slot);
    } finally {
      this.recovering = false;
    }
  }
  private async finishSlot(slot: TenSlot) {
    const result = await this.client.finishTen(slot.playId, slot.finishRequestId, slot.moves, this.signal());
    // Only a page on screen needs the fresh state; launch recovery never opens the playground.
    const refreshOpenPages = () => {
      if (this.value.pages.length > 0) void this.refresh(false);
    };
    if (result.kind === 'ok') {
      await this.slots.clear();
      await this.settlePendingPairedWith(slot);
      this.economyChanged();
      refreshOpenPages();
    } else if (
      result.kind === 'error' &&
      result.error.kind === 'playground' &&
      ['PLAY_NOT_FOUND', 'PLAY_ALREADY_FINALIZED', 'PLAY_EXPIRED'].includes(result.error.code)
    ) {
      await this.slots.clear();
      await this.settlePendingPairedWith(slot);
      refreshOpenPages();
    }
  }
  /**
   * A slot proves its start succeeded: a pending marker with the same finish requestId (left by a kill
   * before the marker removal reached storage) is settled with the slot, so the next start uses new ids.
   */
  private async settlePendingPairedWith(slot: TenSlot) {
    const pending = await this.loadPendingTenStart();
    if (pending !== null && pending !== 'unreadable' && pending.finishRequestId === slot.finishRequestId) {
      this.pendingTenStart = null;
      await this.pendingStarts.clear();
    }
  }

  /**
   * R21: the requestIds for the next Acorn Ten start. A start whose outcome was unknown is retried
   * with the same pair; null when no id could be generated (nothing was sent).
   */
  async tenStartIds(): Promise<TenStartIds | null> {
    const pending = await this.loadPendingTenStart();
    // Unknown is not absence: new ids could orphan an accepted start, so the user retries the read.
    if (pending === 'unreadable') return null;
    if (pending !== null) return pending;
    let ids: TenStartIds;
    try {
      ids = { requestId: await this.client.newRequestId(), finishRequestId: await this.client.newRequestId() };
    } catch {
      return null;
    }
    // Stored before sending: a kill before the reply still lets a relaunch replay this start.
    if (!(await this.pendingStarts.save({ ...ids, createdAt: this.now() }))) return null;
    this.pendingTenStart = ids;
    return ids;
  }
  /**
   * The start reached a terminal answer: a definite refusal, or a started play whose slot is durable
   * (or already closed). Until then the marker stays so a relaunch never closes the play empty.
   */
  settleTenStart(): void {
    this.pendingTenStart = null;
    void this.pendingStarts.clear();
  }
  /** A start with an unknown outcome waits for its replay (it may hold today's last play). */
  get hasPendingTenStart(): boolean {
    return this.pendingTenStart !== null || this.pendingUnreadable;
  }
  /** The pending start from memory or storage; 'unreadable' is not a confirmed absence. */
  private async loadPendingTenStart(): Promise<TenStartIds | null | 'unreadable'> {
    if (this.pendingTenStart) return this.pendingTenStart;
    const stored = await this.pendingStarts.load();
    this.pendingUnreadable = stored === 'unreadable';
    if (stored === null || stored === 'unreadable') return stored;
    if (this.now() - stored.createdAt > PENDING_START_TTL_MS || stored.createdAt > this.now() + 60_000) {
      await this.pendingStarts.clear();
      return null;
    }
    this.pendingTenStart = { requestId: stored.requestId, finishRequestId: stored.finishRequestId };
    return this.pendingTenStart;
  }

  /** Owner change or logout: clear private state (Ten slot included) and stop. */
  async reset(): Promise<void> {
    this.dispose();
    await this.resets.reset();
  }
  dispose(): void {
    this.disposed = true;
    this.abort.abort();
    this.listeners.clear();
  }
  get isDisposed() {
    return this.disposed;
  }
}
