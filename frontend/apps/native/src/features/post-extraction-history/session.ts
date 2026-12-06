import type {
  ExtractionHistoryKind,
  RecentExtractionHistoryItem,
  SavedExtractionHistoryItem,
  SavedExtractionHistorySource,
} from '@pinpop/shared/extraction-job';
import type { ExtractionHistoryQuery, ExtractionHistoryRead } from '../extraction-jobs';

export type HistoryItem = RecentExtractionHistoryItem | SavedExtractionHistoryItem;
export type HistoryTab = 'places' | 'history';

interface Lane {
  readonly items: readonly HistoryItem[];
  readonly cursor: string | null;
  readonly phase: 'idle' | 'loading' | 'ready' | 'error' | 'loading-more' | 'more-error';
}

interface HistoryDetail {
  readonly sourceId: string;
  readonly value: SavedExtractionHistorySource | null;
  readonly phase: 'loading' | 'ready' | 'error' | 'loading-more' | 'more-error';
}

export interface HistorySnapshot {
  readonly tab: HistoryTab;
  readonly lanes: Readonly<Record<ExtractionHistoryKind, Lane>>;
  readonly detail: HistoryDetail | null;
  readonly cardId: string | null;
  readonly openingJob: string | null;
  readonly notice: 'expired' | 'result-unavailable' | 'source-unavailable' | null;
}

export interface HistoryPort {
  owns(): boolean;
  request(query: ExtractionHistoryQuery, signal: AbortSignal): Promise<ExtractionHistoryRead>;
  openResult(jobId: string, signal: AbortSignal): Promise<'opened' | 'missing' | 'unavailable'>;
}

const emptyLane: Lane = { items: [], cursor: null, phase: 'idle' };
const emptySnapshot: HistorySnapshot = {
  tab: 'places',
  lanes: { recent: emptyLane, saved: emptyLane },
  detail: null,
  cardId: null,
  openingJob: null,
  notice: null,
};

const itemKey = (item: HistoryItem) => 'jobId' in item ? item.jobId : item.sourceId;

function appendDistinct<T>(previous: readonly T[], incoming: readonly T[], key: (item: T) => string): T[] {
  const items = new Map(previous.map(item => [key(item), item]));
  for (const item of incoming) items.set(key(item), item);
  return [...items.values()];
}

export function visibleSavedItems(snapshot: HistorySnapshot): readonly HistoryItem[] {
  const shown = new Set(snapshot.lanes.recent.items.flatMap(item => item.sourceId === null ? [] : [item.sourceId]));
  return snapshot.lanes.saved.items.filter(item => item.sourceId !== null && !shown.has(item.sourceId));
}

/** Owner-scoped presentation state. All network reads are explicit or refresh an already open view. */
export class PostExtractionHistorySession {
  private current = emptySnapshot;
  private readonly listeners = new Set<() => void>();
  private readonly requests = new Map<ExtractionHistoryKind | 'source' | 'result', AbortController>();
  private active = false;
  scrollOffset = 0;

  constructor(private readonly port: HistoryPort) {}

  snapshot = () => this.current;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };

  private publish(change: Partial<HistorySnapshot>) {
    this.current = { ...this.current, ...change };
    this.listeners.forEach(listener => listener());
  }

  private admitted() {
    return this.active && this.port.owns();
  }

  private stop(key: ExtractionHistoryKind | 'source' | 'result') {
    this.requests.get(key)?.abort();
    this.requests.delete(key);
  }

  private async run<T>(
    key: ExtractionHistoryKind | 'source' | 'result',
    request: (signal: AbortSignal) => Promise<T>,
    accept: (value: T | undefined) => void,
  ) {
    this.stop(key);
    const controller = new AbortController();
    this.requests.set(key, controller);
    const value = await Promise.resolve().then(() => controller.signal.aborted ? undefined : request(controller.signal))
      .catch(() => undefined);
    if (this.requests.get(key) !== controller) return;
    this.requests.delete(key);
    if (!controller.signal.aborted && this.admitted()) accept(value);
  }

  dispose = () => {
    this.active = false;
    for (const key of this.requests.keys()) this.stop(key);
    this.scrollOffset = 0;
    this.publish(emptySnapshot);
  };

  setActive(active: boolean) {
    if (active === this.active) return;
    this.active = active;
    if (!active) {
      for (const key of this.requests.keys()) this.stop(key);
      const idle = (lane: Lane): Lane => lane.phase === 'loading'
        ? emptyLane : lane.phase === 'loading-more' ? { ...lane, phase: 'ready' } : lane;
      const { lanes, detail } = this.current;
      this.publish({
        lanes: { recent: idle(lanes.recent), saved: idle(lanes.saved) },
        openingJob: null,
        detail: detail?.phase === 'loading-more' ? { ...detail, phase: 'ready' } : detail,
      });
      return;
    }
    if (this.current.tab === 'history') this.ensureLists();
    if (this.current.detail?.phase === 'loading') this.readSource(this.current.detail.sourceId, null);
  }

  setTab = (tab: HistoryTab) => {
    if (!this.admitted() || this.current.tab === tab) return;
    this.publish({ tab, notice: null });
    if (tab === 'history') {
      this.scrollOffset = 0;
      this.refresh();
    } else {
      this.stop('result');
      this.publish({ openingJob: null });
    }
  };

  private ensureLists() {
    for (const kind of ['recent', 'saved'] as const) {
      if (this.current.lanes[kind].phase === 'idle') this.readLane(kind, false);
    }
  }

  refresh = () => {
    if (!this.admitted() || this.current.tab !== 'history') return;
    this.readLane('recent', false);
    this.readLane('saved', false);
    if (this.current.detail) this.readSource(this.current.detail.sourceId, null);
  };

  readLane = (kind: ExtractionHistoryKind, more: boolean) => {
    if (!this.admitted() || this.current.tab !== 'history') return;
    const lane = this.current.lanes[kind];
    if (more && (!lane.cursor || this.requests.has(kind))) return;
    const cursor = more ? lane.cursor : null;
    const setLane = (next: Lane) => this.publish({ lanes: { ...this.current.lanes, [kind]: next } });
    setLane(more ? { ...lane, phase: 'loading-more' } : { ...emptyLane, phase: 'loading' });
    void this.run(kind, signal => this.port.request({ kind, cursor }, signal), result => {
      if (result?.kind !== 'page' || result.value.kind !== kind || (cursor !== null && result.value.nextCursor === cursor)) {
        setLane(more ? { ...lane, phase: 'more-error' } : { ...emptyLane, phase: 'error' });
        return;
      }
      setLane({
        items: appendDistinct(more ? lane.items : [], result.value.items, itemKey),
        cursor: result.value.nextCursor,
        phase: 'ready',
      });
    });
  };

  open = (selected: HistoryItem) => {
    if (!this.admitted() || this.current.tab !== 'history' || this.current.openingJob !== null) return;
    const lane = 'jobId' in selected ? 'recent' : 'saved';
    const items = lane === 'recent' ? this.current.lanes.recent.items : visibleSavedItems(this.current);
    const item = items.find(row => itemKey(row) === itemKey(selected));
    if (!item) return;
    if (!('jobId' in item)) {
      this.readSource(item.sourceId, null);
      return;
    }
    if (item.state !== 'READY') return;
    this.publish({ openingJob: item.jobId, notice: null });
    void this.run('result', signal => this.port.openResult(item.jobId, signal), result => {
      this.publish({ openingJob: null });
      if (result === 'opened') return;
      if (result !== 'missing') {
        this.publish({ notice: 'result-unavailable' });
        return;
      }
      this.refresh();
      if (item.sourceId !== null) this.readSource(item.sourceId, null);
      else this.publish({ notice: 'expired' });
    });
  };

  private readSource(sourceId: string, cursor: string | null) {
    if (!this.admitted()) return;
    const previous = this.current.detail?.sourceId === sourceId ? this.current.detail.value : null;
    const continuation = cursor !== null && previous !== null;
    this.publish({
      notice: null,
      detail: { sourceId, value: continuation ? previous : null, phase: continuation ? 'loading-more' : 'loading' },
    });
    void this.run('source', signal => this.port.request({ kind: 'source', sourceId, cursor }, signal), result => {
      if (result?.kind === 'missing') {
        this.publish({
          detail: null,
          cardId: null,
          notice: 'source-unavailable',
          lanes: {
            ...this.current.lanes,
            saved: { ...this.current.lanes.saved, items: this.current.lanes.saved.items.filter(item => item.sourceId !== sourceId) },
          },
        });
        this.refresh();
      } else if (result?.kind === 'source' && result.value.sourceId === sourceId &&
        (cursor === null || result.value.nextCursor !== cursor)) {
        this.publish({ detail: {
          sourceId,
          phase: 'ready',
          value: continuation ? {
            ...result.value,
            places: appendDistinct(previous.places, result.value.places, place => place.cardId),
          } : result.value,
        } });
      } else {
        this.publish({ detail: { sourceId, value: continuation ? previous : null, phase: continuation ? 'more-error' : 'error' } });
      }
    });
  }

  loadDetail = (more: boolean) => {
    const detail = this.current.detail;
    if (!detail || (more && (!detail.value?.nextCursor || this.requests.has('source')))) return;
    this.readSource(detail.sourceId, more ? detail.value?.nextCursor ?? null : null);
  };

  openPlace = (cardId: string) => {
    if (this.admitted() && this.current.detail?.value?.places.some(place => place.cardId === cardId))
      this.publish({ cardId });
  };

  closePlace = () => {
    this.publish({ cardId: null });
    this.loadDetail(false);
  };

  closeSource = () => {
    this.stop('source');
    this.publish({ cardId: null, detail: null });
  };
}
