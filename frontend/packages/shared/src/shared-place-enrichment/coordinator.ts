import { SHARED_ENRICHMENT_FRESHNESS_SECONDS, SHARED_ENRICHMENT_LIMITS as LIMIT, type AnySharedEnrichmentItem as SharedEnrichmentItem, type SharedEnrichmentProjection, type AnySharedEnrichmentResponse as SharedEnrichmentResponse } from './types';
type RootVersion = {incarnation: string | null; generation: string; revision: string; evaluated: string; sequence: number; retired: Set<string | null>};
type Projection = SharedEnrichmentProjection;
type Cycle = { key: string; end: number; started: number; attempts: number };
type Entry = {
  watchers: Map<number, Projection>; value: SharedEnrichmentItem | null; evaluatedAt: string;
  acceptedSequence: number; invalidatedThrough: number; suppressedAt: number | null; cycle: Cycle | null; due: number;
  detailDue: boolean; expiry: number | null; staleAt: number | null; staleApplied: boolean;
};
export type SharedEnrichmentDispatch = Readonly<{
  sequence: number; scope: number; cardIds: readonly string[]; projection: Projection;
  startedAt: number; deadlineMs: number;
}>;
export type SharedEnrichmentSnapshot = Readonly<Record<string, SharedEnrichmentItem>>;
const running = (item: SharedEnrichmentItem) => item.cacheState === 'REFRESHING';
const revision = (value: string) => BigInt(value);
const cycleKey = (item: SharedEnrichmentItem) => `${item.publicPlaceId}:${item.incarnationId}:${item.generation}`;
/** Memory-only authority. Callers own auth, transport, timers and visibility; queries never schedule collection. */
export class SharedEnrichmentCoordinator {
  private readonly entries = new Map<string, Entry>();
  private readonly roots = new Map<string, RootVersion>();
  private readonly suppressions = new Map<string, {version: string; through: number; source: number}>();
  private readonly flights = new Map<number, SharedEnrichmentDispatch>();
  private readonly listeners = new Set<() => void>();
  private nextSequence = 0;
  private nextWatcher = 0;
  private scope = 0;
  private foreground = true;
  private publication = 0;
  private derivedRevision = 0;
  subscribe(listener: () => void): () => void { this.listeners.add(listener); return () => this.listeners.delete(listener); }
  get version(): number { return this.publication; }
  get libraryVersion(): number { return this.derivedRevision; }
  private publish(derived = false): void {
    this.publication++;
    if (derived) this.derivedRevision++;
    for (const listener of this.listeners) listener();
  }
  watch(cardIds: readonly string[], projection: Projection, now: number): () => void {
    const watcher = ++this.nextWatcher;
    for (const cardId of new Set(cardIds)) {
      let entry = this.entries.get(cardId);
      if (!entry) {
        entry = { watchers: new Map(), value: null, evaluatedAt: '', acceptedSequence: 0, invalidatedThrough: 0, suppressedAt: null,
          cycle: null, due: now, detailDue: projection === 'DETAIL', expiry: null, staleAt: null, staleApplied: false };
        this.entries.set(cardId, entry);
      }
      const wasVisible = entry.watchers.size > 0;
      entry.watchers.set(watcher, projection);
      if (!wasVisible) entry.due = now; // Reopen gets a read, without resetting a generation's polling budget.
      if (projection === 'DETAIL' && entry.value?.enrichment === undefined) entry.detailDue = true;
    }
    return () => { for (const entry of this.entries.values()) entry.watchers.delete(watcher); };
  }
  invalidate(cardIds: readonly string[], now: number): void {
    const publicIds = new Set(cardIds.map(id => this.entries.get(id)?.value?.publicPlaceId).filter(Boolean));
    for (const [id, entry] of this.entries) if (cardIds.includes(id) || entry.value?.publicPlaceId && publicIds.has(entry.value.publicPlaceId)) {
      entry.invalidatedThrough = this.nextSequence;
      entry.due = now;
      entry.detailDue = this.detailWanted(entry);
    }
    this.publish();
  }
  forget(cardIds: readonly string[], now: number): void {
    // Keep subscription registrations while removing every private value and fencing older requests.
    for (const id of cardIds) {
      const entry=this.entries.get(id); if (!entry) continue;
      entry.value=null; entry.invalidatedThrough=this.nextSequence; entry.expiry=null; entry.staleAt=null;
      entry.cycle=null; entry.due=now; entry.detailDue=this.detailWanted(entry);
    }
    this.publish(true);
  }
  private rootCurrent(item: SharedEnrichmentItem): boolean {
    const root=item.publicPlaceId && this.roots.get(item.publicPlaceId);
    return !root || root.incarnation===item.incarnationId && root.generation===item.generation && root.revision===item.publicationRevision;
  }
  /** Removes bytes on authority loss; a late result belongs to the old scope and cannot restore them. */
  reset(): void { this.scope++; this.flights.clear(); this.entries.clear(); this.roots.clear(); this.suppressions.clear(); this.publish(true); }
  setForeground(active: boolean, now: number): void {
    if (this.foreground === active) return;
    this.foreground = active;
    if (!active) this.flights.clear();
    else for (const entry of this.entries.values()) if (entry.watchers.size > 0) entry.due = now;
    this.expire(now);
    this.publish();
  }
  private detailWanted(entry: Entry): boolean { return [...entry.watchers.values()].includes('DETAIL'); }
  private inFlight(cardId: string, projection?: Projection): boolean {
    return [...this.flights.values()].some(flight => (projection === undefined || flight.projection === projection) && flight.cardIds.includes(cardId));
  }
  take(now: number): SharedEnrichmentDispatch | null {
    this.expire(now);
    if (!this.foreground || this.flights.size >= LIMIT.concurrency) return null;
    const available = [...this.entries].filter(([id, entry]) => entry.watchers.size > 0 && !this.inFlight(id) &&
      (entry.due <= now || entry.detailDue && this.detailWanted(entry)));
    if (!available.length) return null;
    const detail = available.find(([, entry]) => this.detailWanted(entry) && (entry.detailDue || entry.due <= now));
    const projection: Projection = detail ? 'DETAIL' : 'SUMMARY';
    const selected = detail ? [detail] : available.slice(0, LIMIT.cards);
    const dispatch: SharedEnrichmentDispatch = { sequence: ++this.nextSequence, scope: this.scope,
      cardIds: selected.map(([id]) => id), projection, startedAt: now, deadlineMs: LIMIT.requestMs };
    for (const [, entry] of selected) {
      if (entry.cycle && entry.value && running(entry.value)) entry.cycle.attempts++;
      entry.due = Number.POSITIVE_INFINITY;
      if (projection === 'DETAIL') entry.detailDue = false;
    }
    this.flights.set(dispatch.sequence, dispatch);
    return dispatch;
  }
  settle(dispatch: SharedEnrichmentDispatch, response: SharedEnrichmentResponse, now: number): boolean {
    if (!this.claim(dispatch)) return false;
    if (response.projection !== dispatch.projection || response.items.length !== dispatch.cardIds.length ||
        response.items.some((item, index) => item.cardId !== dispatch.cardIds[index])) return false;
    let changed = false, derived = false;
    for (const received of response.items) {
      const entry = this.entries.get(received.cardId);
      if (!entry || entry.watchers.size === 0 || dispatch.sequence <= entry.invalidatedThrough) continue;
      const previous = entry.value;
      const barrier = received.publicPlaceId && this.suppressions.get(received.publicPlaceId);
      if (barrier && barrier.version === this.contentVersion(received) && dispatch.sequence <= barrier.through && dispatch.sequence !== barrier.source) {
        entry.due = now; entry.detailDue = this.detailWanted(entry); continue;
      }
      const floor=received.publicPlaceId && this.roots.get(received.publicPlaceId);
      if (floor && (floor.incarnation===received.incarnationId
        ? revision(received.generation)<revision(floor.generation) || revision(received.publicationRevision)<revision(floor.revision) || received.generation===floor.generation && received.publicationRevision===floor.revision && (response.evaluatedAt<floor.evaluated || response.evaluatedAt===floor.evaluated && dispatch.sequence<floor.sequence)
        : received.incarnationId!==null && floor.retired.has(received.incarnationId) || response.evaluatedAt<floor.evaluated || response.evaluatedAt===floor.evaluated && dispatch.sequence<floor.sequence)) {
        entry.due=now; entry.detailDue=this.detailWanted(entry); continue;
      }
      const sameRoot = previous?.incarnationId === received.incarnationId;
      if (dispatch.sequence < entry.acceptedSequence && !sameRoot ||
          sameRoot && previous && revision(received.generation) < revision(previous.generation) ||
          sameRoot && previous && revision(received.publicationRevision) < revision(previous.publicationRevision) ||
          sameRoot && previous && received.publicationRevision === previous.publicationRevision &&
            (response.evaluatedAt < entry.evaluatedAt || response.evaluatedAt === entry.evaluatedAt && dispatch.sequence < entry.acceptedSequence)) continue;
      if (received.publicPlaceId) {
        const retired=floor ? new Set(floor.retired) : new Set<string|null>();
        if (floor && floor.incarnation!==received.incarnationId) retired.add(floor.incarnation);
        this.roots.set(received.publicPlaceId,{incarnation:received.incarnationId,generation:received.generation,
          revision:received.publicationRevision,evaluated:response.evaluatedAt,sequence:dispatch.sequence,retired});
      }
      const sameRevision = sameRoot && previous?.publicationRevision === received.publicationRevision;
      let value = received;
      if (dispatch.projection === 'SUMMARY') {
        const canKeep = sameRevision && received.textValidity !== null && previous?.enrichment !== undefined;
        value = canKeep ? { ...received, enrichment: previous.enrichment } : received;
        if (!canKeep && this.detailWanted(entry)) entry.detailDue = true;
      }
      const lostText=received.textValidity===null&&(previous?.textValidity!=null||previous?.enrichment!=null||[...this.entries.values()].some(sibling=>sibling.value?.publicPlaceId===received.publicPlaceId&&this.contentVersion(sibling.value)===this.contentVersion(received)&&(sibling.value.textValidity!==null||sibling.value.enrichment!=null)));
      if (received.textValidity === null && (received.textStatus==='SKIPPED'||lostText)) {
        entry.suppressedAt = now;
        value = { ...value, ...(dispatch.projection === 'DETAIL' || previous?.enrichment !== undefined ? { enrichment: null } : {}) };
      } else if (sameRevision && entry.suppressedAt !== null && dispatch.startedAt < entry.suppressedAt) {
        value = { ...value, enrichment: null };
        if (this.detailWanted(entry)) entry.detailDue = true;
      } else entry.suppressedAt = null;
      const removedImages = new Set<string>();
      const visibleImages = new Set(received.images.map(image => image.id));
      for (const sibling of this.entries.values()) if (sibling.value?.publicPlaceId === received.publicPlaceId && this.contentVersion(sibling.value) === this.contentVersion(received)) {
        for (const image of sibling.value.images) if (!visibleImages.has(image.id)) removedImages.add(image.id);
      }
      const suppressText = lostText || received.textValidity===null && received.textStatus==='SKIPPED';
      if (suppressText || removedImages.size > 0) {
        derived = this.suppressSiblings(received, suppressText, removedImages, now, dispatch.sequence) || derived;
      }
      const key = cycleKey(received);
      if (running(received) && entry.cycle?.key !== key) {
        entry.cycle = { key, started: dispatch.startedAt, attempts: 1,
          end: Math.min(dispatch.startedAt + LIMIT.cycleMs,
            dispatch.startedAt + Math.max(0, Date.parse(received.processingDeadline!) + 30000 - Date.parse(response.evaluatedAt))) };
      }
      entry.expiry = this.deadline(received.displayUntil, response.evaluatedAt, dispatch.startedAt);
      entry.staleAt = this.deadline(received.freshUntil, response.evaluatedAt, dispatch.startedAt);
      entry.staleApplied = received.cacheState === 'STALE' || received.freshUntil !== null && Date.parse(received.freshUntil) <= Date.parse(response.evaluatedAt);
      entry.acceptedSequence = Math.max(entry.acceptedSequence, dispatch.sequence);
      entry.evaluatedAt = response.evaluatedAt;
      entry.value = value;
      entry.due = this.nextDue(entry, now);
      if (value.publicPlaceId !== null) for (const [id, sibling] of this.entries) {
        const cached = sibling.value;
        if (id !== value.cardId && cached?.publicPlaceId === value.publicPlaceId &&
            (cached.incarnationId !== value.incarnationId ||
              revision(cached.generation) < revision(value.generation) || revision(cached.publicationRevision) < revision(value.publicationRevision))) {
          sibling.due = now;
          sibling.detailDue = this.detailWanted(sibling);
        }
      }
      changed = true;
      if (previous && (previous.textStatus !== value.textStatus || previous.publicationRevision !== value.publicationRevision ||
          previous.incarnationId !== value.incarnationId || previous.cacheState !== value.cacheState)) derived = true;
    }
    this.expire(now);
    if (changed) this.publish(derived);
    return changed;
  }
  fail(dispatch: SharedEnrichmentDispatch, now: number, kind: 'transient' | 'authority' = 'transient', retryAfterMs = 2000): void {
    if (!this.claim(dispatch)) return;
    for (const id of dispatch.cardIds) {
      const entry = this.entries.get(id);
      if (!entry || entry.watchers.size === 0 || dispatch.sequence <= entry.invalidatedThrough) continue;
      if (kind === 'authority') {
        entry.value = null; entry.suppressedAt = now; entry.expiry = null; entry.staleAt = null;
        entry.acceptedSequence = dispatch.sequence;
      }
      entry.due = Math.max(now + Math.min(Math.max(retryAfterMs, 2000), LIMIT.revalidateMs), this.nextDue(entry, now));
      entry.detailDue = false;
    }
    this.publish(kind === 'authority');
  }
  private contentVersion(item: SharedEnrichmentItem): string { return `${cycleKey(item)}:${item.publicationRevision}`; }
  private suppressSiblings(item: SharedEnrichmentItem, text: boolean, removed: ReadonlySet<string>, now: number, source: number): boolean {
    if (!item.publicPlaceId) return false;
    const version = this.contentVersion(item);
    let changed = false;
    for (const [id, sibling] of this.entries) {
      const cached = sibling.value;
      if (id === item.cardId || cached?.publicPlaceId !== item.publicPlaceId || this.contentVersion(cached) !== version) continue;
      if (!(text && (cached.textValidity !== null || cached.enrichment != null)) && !cached.images.some(image => removed.has(image.id))) continue;
      changed = true;
      const images = cached.images.filter(image => !removed.has(image.id)).map((image, order) => ({...image, order, label: `장소 사진 ${order + 1}`}));
      const textValidity=text?null:cached.textValidity;
      const finite=[textValidity?.displayUntil,...images.map(image=>image.displayUntil)].filter((value):value is string=>value!=null).sort();
      const displayUntil=finite[0]??null;
      // Keep this card's conservative request-start clock anchor when suppressing shared content.
      sibling.expiry=displayUntil===null?null:sibling.expiry!==null&&cached.displayUntil!==null?sibling.expiry+Date.parse(displayUntil)-Date.parse(cached.displayUntil):now;
      const visible=textValidity!==null||images.length>0;
      sibling.value = {...cached,images,textValidity,displayUntil,...(text?{enrichment:null,textStatus:item.textStatus}:{}),
        cacheState:item.cacheState==='REFRESHING'?'REFRESHING':visible?cached.cacheState:'SKIPPED',
        ...(!visible?{freshUntil:null,researchedAt:null}:{}),
        ...(!visible&&item.cacheState!=='REFRESHING'?{processingDeadline:null,retryAfter:null}: {})};
      if(!visible)sibling.staleAt=null;
      sibling.due = now; sibling.detailDue = this.detailWanted(sibling);
    }
    const existing = this.suppressions.get(item.publicPlaceId);
    const prior = this.entries.get(item.cardId)?.value;
    const selfChanged = prior && this.contentVersion(prior) === version &&
      (text && (prior.textValidity !== null || prior.enrichment != null) || prior.images.some(image => removed.has(image.id)));
    // Repeated terminal reads must not invalidate the library or ping-pong sibling reads.
    if (changed || selfChanged || existing?.version !== version)
      this.suppressions.set(item.publicPlaceId, {version, through: this.nextSequence, source});
    return changed || Boolean(selfChanged);
  }
  accepted(dispatch: SharedEnrichmentDispatch, cardId: string): boolean {
    const entry = this.entries.get(cardId);
    return dispatch.scope === this.scope && entry?.acceptedSequence === dispatch.sequence && dispatch.sequence > entry.invalidatedThrough;
  }
  private claim(dispatch: SharedEnrichmentDispatch): boolean {
    if (dispatch.scope !== this.scope || this.flights.get(dispatch.sequence) !== dispatch) return false;
    this.flights.delete(dispatch.sequence); return true;
  }
  private nextDue(entry: Entry, now: number): number {
    const cycle = entry.cycle;
    if (entry.value && running(entry.value)) {
      if (cycle && cycle.attempts < LIMIT.dispatches && now < cycle.end) {
        const next = now + (now - cycle.started < 20000 ? 2000 : 10000);
        if (next < cycle.end) return next;
      }
      return Number.POSITIVE_INFINITY;
    }
    return now + LIMIT.revalidateMs;
  }
  private deadline(value: string | null, evaluatedAt: string, started: number): number | null {
    return value === null ? null : started + Math.max(0, Date.parse(value) - Date.parse(evaluatedAt));
  }
  expire(now: number): void {
    let changed = false;
    for (const entry of this.entries.values()) {
      if (!entry.value) continue;
      if (entry.expiry !== null && now >= entry.expiry) {
        const prior=entry.value, boundary=Date.parse(prior.displayUntil!);
        const reached=(value:string|null)=>value!==null&&entry.expiry!+Date.parse(value)-boundary<=now;
        const remaining=prior.images.filter(image=>!reached(image.displayUntil)).map((image,order)=>({...image,order,label:`장소 사진 ${order+1}`}));
        const textExpired=prior.textValidity!==null&&reached(prior.textValidity.displayUntil);
        const textValidity=textExpired?null:prior.textValidity;
        const finite=[textValidity?.displayUntil,...remaining.map(image=>image.displayUntil)].filter((value):value is string=>value!==null&&value!==undefined).sort();
        const displayUntil=finite[0]??null;
        const nextExpiry=displayUntil===null?null:entry.expiry+Date.parse(displayUntil)-boundary;
        const removed=new Set(prior.images.filter(image=>!remaining.some(valid=>valid.id===image.id)).map(image=>image.id));
        const visible=textValidity!==null||remaining.length>0;
        entry.value={...prior,images:remaining,textValidity,...(textExpired?{enrichment:null}: {}),

          cacheState:prior.cacheState==='REFRESHING'?'REFRESHING':visible?(textExpired?'STALE':prior.cacheState):'SKIPPED',
          researchedAt:visible?prior.researchedAt:null,freshUntil:visible?prior.freshUntil:null,displayUntil,
          ...(!visible&&prior.cacheState!=='REFRESHING'?{processingDeadline:null,retryAfter:null}: {})};
        this.suppressSiblings(entry.value,textExpired,removed,now,0);
        entry.expiry=nextExpiry;if(!visible)entry.staleAt=null;if(textExpired)entry.suppressedAt=now;entry.due=now;changed=true;
      } else if (!entry.staleApplied && entry.staleAt !== null && now >= entry.staleAt) {
        entry.staleApplied = true;
        const facts=entry.value.enrichment;
        // The server read clock plus conservative request-start deadline is independent of the device wall clock.
        const evaluatedAt=entry.value.freshUntil!;
        entry.value = { ...entry.value, cacheState: entry.value.cacheState === 'FRESH' ? 'STALE' : entry.value.cacheState,
          ...(facts ? {enrichment:{...facts, freshness:{evaluatedAt, staleCitationIds:facts.graph.citations.filter(c=>Date.parse(evaluatedAt)-Date.parse(c.publishedAt??c.observedAt)>=SHARED_ENRICHMENT_FRESHNESS_SECONDS * 1000).map(c=>c.id)}}} : {}) };
        entry.due = now; changed = true;
      }
    }
    if (changed) this.publish(true);
  }
  snapshot(cardIds?: readonly string[]): SharedEnrichmentSnapshot {
    if (!this.foreground) return {};
    return Object.fromEntries([...this.entries].filter(([id, entry]) => entry.value !== null && this.rootCurrent(entry.value) && (cardIds === undefined || cardIds.includes(id)))
      .map(([id, entry]) => [id, entry.value!]));
  }
  delay(now: number): number | null {
    if (!this.foreground) return null;
    let next = Number.POSITIVE_INFINITY;
    for (const [id, entry] of this.entries) if (entry.watchers.size > 0) {
      next = Math.min(next, entry.expiry ?? Number.POSITIVE_INFINITY,
        !entry.staleApplied ? entry.staleAt ?? Number.POSITIVE_INFINITY : Number.POSITIVE_INFINITY);
      if (!this.inFlight(id)) next = Math.min(next, entry.detailDue && this.detailWanted(entry) ? now : entry.due);
    }
    return Number.isFinite(next) ? Math.min(LIMIT.revalidateMs, Math.max(0, next - now)) : null;
  }
}
