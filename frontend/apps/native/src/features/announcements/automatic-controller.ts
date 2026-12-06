import {
  parseAnnouncementDetailResponse,
  parseAnnouncementListResponse,
  type AnnouncementDetail,
  type AnnouncementSummary,
} from '@pinpop/shared/announcements';
import { assertCommunicationOrder, parseCommunicationProblem } from '@pinpop/shared/support';
import type { NativeCommunicationRequest, NativeCommunicationResponse } from '../auth';
import { AnnouncementConfirmationStore } from './confirmation-store';
import { comparePublishedAnnouncements, publicationKey, samePublication } from './publication';

export const AUTOMATIC_ANNOUNCEMENT_LIMITS = {
  pages: 25, records: 500, catalogMs: 30_000, requestMs: 8_000,
} as const;

export type AutomaticAnnouncementContext = Readonly<{
  owner: number | null;
  entry: string | null;
  foreground: boolean;
  available: boolean;
}>;
export type AutomaticAnnouncementSnapshot = Readonly<{
  phase: 'waiting' | 'loading' | 'open' | 'closed' | 'deferred';
  visible: boolean;
  items: readonly AnnouncementSummary[];
  index: number;
  details: Readonly<Record<string, AnnouncementDetail>>;
  contentErrors: Readonly<Record<string, boolean>>;
  confirming: boolean;
  confirmationError: boolean;
}>;
export interface AutomaticAnnouncementPorts {
  request(request: NativeCommunicationRequest, signal: AbortSignal): Promise<NativeCommunicationResponse>;
  now?: () => number;
}
const initial = (): AutomaticAnnouncementSnapshot => ({
  phase: 'waiting', visible: false, items: [], index: 0, details: {}, contentErrors: {},
  confirming: false, confirmationError: false,
});

/** App owns admission inputs; the feature owns all request, selection and journal state. */
export class AutomaticAnnouncementController {
  private state = initial();
  private listeners = new Set<() => void>();
  private context: AutomaticAnnouncementContext | null = null;
  private identity: string | null = null;
  private generation = 0;
  private catalogVersion = 0;
  private detailVersion = 0;
  private dispatched = 0;
  private catalogStartedAt: number | null = null;
  private catalogAbort: AbortController | null = null;
  private detailAbort: AbortController | null = null;
  private catalogFlight: Promise<void> | null = null;
  private detailFlight: Promise<void> | null = null;
  private disposed = false;
  private readonly now: () => number;
  private readonly unsubscribe: () => void;

  constructor(readonly store: AnnouncementConfirmationStore, private readonly ports: AutomaticAnnouncementPorts) {
    this.now = ports.now ?? (() => performance.now());
    this.unsubscribe = store.subscribe(() => this.reconcile());
    void store.initialize();
  }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };
  private publish(patch: Partial<AutomaticAnnouncementSnapshot>) {
    if (this.disposed) return;
    this.state = Object.freeze({ ...this.state, ...patch });
    this.listeners.forEach(listener => listener());
  }
  private canPresent() {
    return !this.disposed && this.identity !== null
      && this.context?.available === true && this.context.foreground;
  }
  private cancelCatalog() {
    this.catalogVersion++;
    this.catalogAbort?.abort();
    this.catalogAbort = null;
    this.catalogFlight = null;
  }
  private cancelDetails() {
    this.detailVersion++;
    this.detailAbort?.abort();
    this.detailAbort = null;
    this.detailFlight = null;
  }
  update = (next: AutomaticAnnouncementContext) => {
    if (this.disposed) return;
    const identity = next.owner === null || next.entry === null ? null : JSON.stringify([next.owner, next.entry]);
    if (identity !== this.identity) {
      ++this.generation;
      this.cancelCatalog();
      this.cancelDetails();
      this.identity = identity;
      this.catalogStartedAt = null;
      this.dispatched = 0;
      this.state = initial();
    }
    this.context = next;
    if (!this.canPresent()) {
      this.cancelCatalog();
      this.cancelDetails();
      this.publish({ visible: false, ...(this.state.phase === 'loading' ? { phase: 'waiting' as const } : {}) });
      return;
    }
    this.reconcile();
  };
  private reconcile() {
    if (!this.canPresent()) return;
    if (this.state.phase === 'open') {
      this.publish({ visible: true });
      this.loadNeighborhood();
    } else if (this.state.phase === 'waiting' && this.store.snapshot().readable && !this.catalogFlight) {
      this.startCatalog();
    }
  }

  /** Race abort/deadline even when an injected transport ignores AbortSignal. */
  private request(request: NativeCommunicationRequest, parent: AbortSignal, deadlineMs: number) {
    const abort = new AbortController();
    let rejectStop!: (reason: Error) => void;
    const stopped = new Promise<never>((_, reject) => { rejectStop = reject; });
    const stop = () => { abort.abort(); rejectStop(new Error('Announcement request interrupted')); };
    parent.addEventListener('abort', stop, { once: true });
    const timer = setTimeout(stop, Math.max(0, deadlineMs));
    const transport = Promise.resolve().then(() => {
      if (parent.aborted || abort.signal.aborted) throw new Error('Announcement request interrupted');
      return this.ports.request(request, abort.signal);
    });
    if (parent.aborted) stop();
    return Promise.race([transport, stopped]).finally(() => {
      clearTimeout(timer);
      parent.removeEventListener('abort', stop);
    });
  }
  private startCatalog() {
    const version = ++this.catalogVersion;
    const generation = this.generation;
    const abort = new AbortController();
    this.catalogAbort = abort;
    this.publish({ phase: 'loading', visible: false });
    this.catalogFlight = this.collectCatalog(abort.signal).then(items => {
      if (abort.signal.aborted || version !== this.catalogVersion || generation !== this.generation || !this.canPresent()) return;
      const unread = items.filter(item => !this.store.has(item));
      this.publish({ phase: unread.length ? 'open' : 'closed', visible: unread.length > 0, items: unread });
      if (unread.length) this.loadNeighborhood();
    }).catch(() => {
      if (!abort.signal.aborted && version === this.catalogVersion && generation === this.generation)
        this.publish({ phase: 'deferred', visible: false });
    }).finally(() => {
      if (version === this.catalogVersion) { this.catalogFlight = null; this.catalogAbort = null; }
    });
  }
  private async collectCatalog(signal: AbortSignal): Promise<readonly AnnouncementSummary[]> {
    const items: AnnouncementSummary[] = [];
    const seen = new Set<string>();
    let cursor: string | null = null;
    for (;;) {
      if (this.catalogStartedAt === null) this.catalogStartedAt = this.now();
      const remaining = AUTOMATIC_ANNOUNCEMENT_LIMITS.catalogMs - (this.now() - this.catalogStartedAt);
      if (remaining <= 0 || this.dispatched >= AUTOMATIC_ANNOUNCEMENT_LIMITS.pages) throw new Error('Catalog incomplete');
      this.dispatched++;
      const result = await this.request({ kind: 'announcements', cursor }, signal,
        Math.min(AUTOMATIC_ANNOUNCEMENT_LIMITS.requestMs, remaining));
      if (signal.aborted || this.now() - this.catalogStartedAt >= AUTOMATIC_ANNOUNCEMENT_LIMITS.catalogMs)
        throw new Error('Catalog incomplete');
      if (result.kind !== 'response' || result.status !== 200) throw new Error('Catalog incomplete');
      const page = parseAnnouncementListResponse(result.body);
      items.push(...page.items);
      if (items.length > AUTOMATIC_ANNOUNCEMENT_LIMITS.records) throw new Error('Catalog incomplete');
      assertCommunicationOrder(items, item => item.id, comparePublishedAnnouncements);
      if (page.nextCursor === null) return items;
      if (seen.has(page.nextCursor)) throw new Error('Catalog incomplete');
      seen.add(page.nextCursor);
      cursor = page.nextCursor;
    }
  }

  private neighborhood(): readonly AnnouncementSummary[] {
    const { items, index } = this.state;
    return [items[index], items[index + 1], items[index - 1]].filter((item): item is AnnouncementSummary => !!item);
  }
  private trimCache() {
    const keys = new Set(this.neighborhood().map(publicationKey));
    this.publish({
      details: Object.fromEntries(Object.entries(this.state.details).filter(([key]) => keys.has(key))),
      contentErrors: Object.fromEntries(Object.entries(this.state.contentErrors).filter(([key]) => keys.has(key))),
    });
  }
  private loadNeighborhood() {
    if (!this.canPresent() || this.state.phase !== 'open' || this.detailFlight || this.state.confirming) return;
    this.trimCache();
    const targets = this.neighborhood().filter(item => {
      const key = publicationKey(item);
      return !this.state.details[key] && !this.state.contentErrors[key];
    });
    if (!targets.length) return;
    const version = ++this.detailVersion;
    const generation = this.generation;
    const abort = new AbortController();
    this.detailAbort = abort;
    this.detailFlight = (async () => {
      for (const item of targets) {
        const key = publicationKey(item);
        try {
          const response = await this.request({ kind: 'announcement', id: item.id }, abort.signal,
            AUTOMATIC_ANNOUNCEMENT_LIMITS.requestMs);
          if (abort.signal.aborted || version !== this.detailVersion || generation !== this.generation || !this.canPresent()) return;
          if (response.kind !== 'response') throw new Error('Content unavailable');
          if (response.status === 404 && parseCommunicationProblem(response.body, 404).code === 'NOT_FOUND') {
            this.removeCandidate(key);
            return;
          }
          if (response.status !== 200) throw new Error('Content unavailable');
          const detail = parseAnnouncementDetailResponse(response.body);
          if (!samePublication(item, detail)) {
            this.dismiss();
            return;
          }
          this.publish({ details: { ...this.state.details, [key]: detail } });
        } catch {
          if (abort.signal.aborted || version !== this.detailVersion || generation !== this.generation) return;
          this.publish({ contentErrors: { ...this.state.contentErrors, [key]: true } });
        }
      }
    })().finally(() => {
      if (version === this.detailVersion) { this.detailFlight = null; this.detailAbort = null; }
    });
  }
  currentDetail = (): AnnouncementDetail | null => {
    const item = this.state.items[this.state.index];
    return item ? this.state.details[publicationKey(item)] ?? null : null;
  };
  select = (index: number) => {
    if (!this.canPresent() || this.state.phase !== 'open' || this.state.confirming || !Number.isInteger(index)) return;
    const next = Math.max(0, Math.min(this.state.items.length - 1, index));
    if (next === this.state.index) return;
    this.cancelDetails();
    this.publish({ index: next, confirmationError: false });
    this.loadNeighborhood();
  };
  retryDetail = () => {
    if (!this.canPresent() || this.state.phase !== 'open' || this.state.confirming) return;
    const item = this.state.items[this.state.index];
    if (!item) return;
    this.cancelDetails();
    const errors = { ...this.state.contentErrors };
    delete errors[publicationKey(item)];
    this.publish({ contentErrors: errors });
    this.loadNeighborhood();
  };
  private removeCandidate(key: string) {
    this.cancelDetails();
    const selected = this.state.items[this.state.index];
    const items = this.state.items.filter(item => publicationKey(item) !== key);
    const preserved = selected && publicationKey(selected) !== key
      ? items.findIndex(item => samePublication(selected, item)) : this.state.index;
    const index = preserved >= 0 && preserved < items.length ? preserved : 0;
    this.publish({ items, index,
      ...(items.length ? {} : { phase: 'closed' as const, visible: false, details: {}, contentErrors: {} }) });
    if (items.length) this.loadNeighborhood();
  }
  confirm = async (): Promise<void> => {
    if (!this.canPresent() || this.state.phase !== 'open' || this.state.confirming) return;
    const item = this.state.items[this.state.index];
    const detail = this.currentDetail();
    if (!item || !detail || !samePublication(item, detail)) return;
    const batch = this.state.items.map(({ id, publishedAt }) => ({ id, publishedAt }));
    const generation = this.generation;
    this.cancelDetails();
    this.publish({ confirming: true, confirmationError: false });
    try {
      await this.store.confirmAll(batch);
      if (this.disposed || generation !== this.generation || this.state.phase !== 'open') return;
      this.dismiss();
    } catch {
      if (!this.disposed && generation === this.generation && this.state.phase === 'open') {
        this.publish({ confirming: false, confirmationError: true });
        this.loadNeighborhood();
      }
    }
  };
  dismiss = () => {
    if (this.disposed) return;
    ++this.generation;
    this.cancelCatalog();
    this.cancelDetails();
    this.publish({ ...initial(), phase: 'closed' });
  };
  dispose = () => {
    this.cancelCatalog();
    this.cancelDetails();
    this.disposed = true;
    this.unsubscribe();
    this.listeners.clear();
    this.state = { ...initial(), phase: 'closed' };
  };
}
