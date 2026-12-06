import { naverBookmarkImportContract } from '@pinpop/shared';
import type { NativeNaverImportResponse } from '../auth';

const { NAVER_IMPORT_LIMITS, naverBookmarkPreviewInput } = naverBookmarkImportContract;
type NaverImportPreview = naverBookmarkImportContract.NaverImportPreview;
type NaverImportResolution = naverBookmarkImportContract.NaverImportResolution;
type NaverImportSaveResult = naverBookmarkImportContract.NaverImportSaveResult;
type NaverImportSaveRow = naverBookmarkImportContract.NaverImportSaveRow;

const MAX_SELECTION = 100;
const MAX_PREFETCH = 10;
const BUFFER_MS = 10_000;
const MIN_PROOF_MS = 30_000;

export interface ImportOwner {
  readonly principal: number | string;
  readonly dataEpoch: string | null;
}

export interface NaverImportPort {
  owner(): ImportOwner | null;
  preview(url: string, signal: AbortSignal): Promise<NativeNaverImportResponse<NaverImportPreview>>;
  resolve(token: string, signal: AbortSignal): Promise<NativeNaverImportResponse<NaverImportResolution>>;
  save(rows: readonly NaverImportSaveRow[], signal: AbortSignal): Promise<NativeNaverImportResponse<NaverImportSaveResult[]>>;
  createKey(): Promise<string>;
  now(): number;
  saved(results: readonly NaverImportSaveResult[]): void;
}

type RowOutcome = NaverImportSaveResult['state'] | 'NEEDS_CHECK';
type ImportPhase = 'entry' | 'loading' | 'list' | 'saving' | 'result' | 'error';

export interface NaverImportView {
  readonly open: boolean;
  readonly phase: ImportPhase;
  readonly input: string;
  readonly snapshot: NaverImportPreview | null;
  readonly selected: readonly string[];
  readonly outcomes: Readonly<Record<string, RowOutcome>>;
  readonly checkingItem: string | null;
  readonly currentItem: string | null;
  readonly message: string | null;
  readonly retryAt: number | null;
}

type PreparedRow = Readonly<{ row: NaverImportSaveRow; expiresAt: number }>;
type ResolutionRequest = Readonly<{
  abort: AbortController;
  done: Promise<void>;
}>;

const emptyView = (): NaverImportView => ({
  open: false, phase: 'entry', input: '', snapshot: null, selected: [], outcomes: {},
  checkingItem: null, currentItem: null, message: null, retryAt: null,
});

function sameOwner(a: ImportOwner | null, b: ImportOwner | null): boolean {
  return a !== null && b !== null && a.principal === b.principal &&
    (a.dataEpoch === null || a.dataEpoch === b.dataEpoch);
}

function previewMessage(response: NativeNaverImportResponse<NaverImportPreview>): string {
  if (response.kind === 'problem') {
    switch (response.code) {
      case 'LIST_LIMIT_EXCEEDED': return '장소가 1,000곳 이하인 저장 목록을 공유해 주세요.';
      case 'INVALID_URL':
      case 'UNSUPPORTED_SOURCE': return '공유 가능한 네이버 지도 저장 목록의 링크를 넣어 주세요.';
      case 'IMPORT_ACCESS_DENIED': return '네이버 지도에서 공유 상태를 확인해 주세요.';
      case 'RATE_LIMITED': return '잠시 후 목록을 다시 불러와 주세요.';
    }
  }
  return '목록을 불러오지 못했어요. 공유 링크를 확인해 주세요.';
}

export class NaverImportController {
  private view = emptyView();
  private readonly listeners = new Set<() => void>();
  private owner: ImportOwner | null = null;
  private generation = 0;
  private foreground = true;
  private stopped = false;
  private invalidated = false;
  private busy = false;
  private requestInFlight = false;
  private previewAbort: AbortController | null = null;
  private resolution: ResolutionRequest | null = null;
  private prefetchTimer: ReturnType<typeof setTimeout> | null = null;
  private preparedEpoch: string | null = null;
  private readonly prefetched = new Set<string>();
  private readonly prepared = new Map<string, PreparedRow>();
  private readonly unknown = new Map<string, PreparedRow>();

  constructor(private readonly port: NaverImportPort) {}

  getSnapshot = () => this.view;

  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  private update(patch: Partial<NaverImportView>) {
    this.view = { ...this.view, ...patch };
    for (const listener of this.listeners) listener();
  }

  private clear() {
    ++this.generation;
    this.previewAbort?.abort();
    this.previewAbort = null;
    this.cancelResolution();
    this.prefetched.clear();
    this.preparedEpoch = null;
    this.invalidated = false;
    this.owner = null;
    this.busy = false;
    this.stopped = true;
    this.prepared.clear();
    this.unknown.clear();
    this.update(emptyView());
  }

  syncOwner() {
    if (this.owner === null) return;
    const current = this.port.owner();
    if (!sameOwner(this.owner, current)) this.clear();
    else if (current?.dataEpoch != null && this.preparedEpoch !== null && current.dataEpoch !== this.preparedEpoch) {
      this.clear();
    } else this.owner = current;
  }

  private owns(generation: number) {
    if (generation !== this.generation) return false;
    this.syncOwner();
    return generation === this.generation && this.owner !== null;
  }

  setForeground(foreground: boolean) {
    this.foreground = foreground;
    this.syncOwner();
    if (foreground) {
      if (this.view.phase === 'list' && !this.busy) this.stopped = false;
      this.prefetch();
      return;
    }
    this.stopped = true;
    this.previewAbort?.abort();
    this.cancelResolution();
  }

  canOpenShared() {
    return this.foreground && !this.view.open && !this.busy && !this.requestInFlight &&
      this.unknown.size === 0 && this.port.owner() !== null;
  }

  open(input?: string): boolean {
    this.syncOwner();
    const owner = this.port.owner();
    if (owner === null || !this.foreground || (this.requestInFlight && !this.busy)) return false;
    if (this.busy || this.unknown.size > 0) {
      if (input !== undefined) return false;
      this.update({ open: true });
      return true;
    }
    this.clear();
    this.owner = owner;
    this.update({ open: true, ...(input === undefined ? {} : { input }) });
    if (input !== undefined) void this.load();
    return true;
  }

  openForReshare(): boolean {
    if (!this.canOpenShared() || !this.open()) return false;
    this.update({ message: '네이버 지도에서 목록 링크를 다시 공유하거나 붙여넣어 주세요.' });
    return true;
  }

  close() {
    this.stopped = true;
    this.previewAbort?.abort();
    this.cancelResolution();
    if (this.busy || this.unknown.size > 0) this.update({ open: false });
    else this.clear();
  }

  pause() {
    this.stopped = true;
    this.cancelResolution();
  }

  editInput(input: string) {
    if (this.view.phase === 'entry' && !this.busy) this.update({ input, message: null });
  }

  editLink() {
    if (!this.view.open || this.busy || this.unknown.size > 0) return;
    this.open();
  }

  async load() {
    this.syncOwner();
    if (!this.view.open || !this.foreground || this.busy || this.requestInFlight || this.owner === null || this.unknown.size > 0) return;
    if (this.view.retryAt !== null && this.port.now() < this.view.retryAt) return;
    let input: string;
    try { input = naverBookmarkPreviewInput(this.view.input); }
    catch {
      this.update({ message: '공유 가능한 네이버 지도 저장 목록의 링크를 넣어 주세요.' });
      return;
    }
    const previous = this.view;
    this.cancelResolution();
    const generation = ++this.generation;
    const abort = new AbortController();
    this.previewAbort = abort;
    this.busy = true;
    this.update({ phase: 'loading', message: null, retryAt: null });
    try {
      const response = await this.port.preview(input, abort.signal);
      if (!this.owns(generation)) return;
      if (abort.signal.aborted) {
        if (response.kind === 'unobserved' || response.kind === 'inactive') {
          this.update({ phase: previous.phase, message: previous.message });
        } else {
          this.update({ phase: 'error', snapshot: null, selected: [], outcomes: {},
            message: '목록을 다시 불러와 주세요.' });
        }
        return;
      }
      if (response.kind === 'success') {
        this.prepared.clear();
        this.prefetched.clear();
        this.preparedEpoch = null;
        this.invalidated = false;
        this.stopped = false;
        const snapshot = response.value;
        const usable = snapshot.selectionScope !== 'NONE' && Date.parse(snapshot.expiresAt) > this.port.now();
        this.update({
          snapshot, selected: [], outcomes: {}, checkingItem: null, phase: usable ? 'list' : 'error',
          message: usable ? null : '목록이 바뀌었어요. 다시 불러와 주세요.',
        });
      } else if (response.kind === 'unobserved' && previous.snapshot !== null &&
                 previous.snapshot.selectionScope !== 'NONE' && Date.parse(previous.snapshot.expiresAt) > this.port.now()) {
        this.update({ phase: 'list', message: '다시 불러오지 못했어요. 이전에 불러온 장소를 확인해 주세요.' });
      } else {
        this.prepared.clear();
        this.update({
          snapshot: null, selected: [], outcomes: {}, phase: 'error', message: previewMessage(response),
          retryAt: response.kind === 'problem' ? response.retryAt : null,
        });
      }
    } catch {
      if (this.owns(generation)) this.update({
        snapshot: null, selected: [], outcomes: {}, phase: 'error',
        message: '목록을 불러오지 못했어요. 공유 링크를 확인해 주세요.',
      });
    } finally {
      if (this.owns(generation)) {
        this.busy = false;
        this.previewAbort = null;
        if (!this.view.open) this.clear();
        else this.prefetch();
      }
    }
  }

  private select(ids: readonly string[]) {
    if (this.view.snapshot !== null && Date.parse(this.view.snapshot.expiresAt) <= this.port.now()) {
      this.update({ phase: 'error', selected: [], message: '목록이 만료됐어요. 다시 불러와 주세요.' });
      return;
    }
    this.update(ids.length <= MAX_SELECTION
      ? { selected: ids, message: null }
      : { message: '한 번에 100곳까지 선택할 수 있어요.' });
    this.prefetch();
  }

  toggle(id: string) {
    if (this.view.phase !== 'list' || this.busy || this.unknown.size > 0) return;
    if (!this.view.snapshot?.items.some((item) => item.itemId === id && item.itemToken !== null)) return;
    const selected = this.view.selected;
    this.select(selected.includes(id) ? selected.filter((item) => item !== id) : [...selected, id]);
  }

  toggleAll() {
    if (this.view.phase !== 'list' || this.busy || this.unknown.size > 0) return;
    const ids = this.view.snapshot?.items.filter((item) => item.itemToken !== null).map((item) => item.itemId) ?? [];
    this.select(ids.length === this.view.selected.length ? [] : ids);
  }

  private cancelResolution() {
    if (this.prefetchTimer !== null) {
      clearTimeout(this.prefetchTimer);
      this.prefetchTimer = null;
    }
    this.resolution?.abort.abort();
    if (this.view.checkingItem !== null) this.update({ checkingItem: null });
  }

  private async prepare(itemId: string, token: string, snapshotId: string) {
    const generation = this.generation;
    const current = () => this.canDispatch(generation) && this.view.snapshot?.snapshotId === snapshotId;
    while (this.resolution !== null) {
      const pending = this.resolution;
      await pending.done;
      if (!current()) return null;
    }
    const cached = this.prepared.get(itemId);
    if (cached !== undefined && cached.expiresAt > this.port.now()) return 'READY';
    if (this.view.outcomes[itemId] === 'NEEDS_CHECK') return 'NEEDS_CHECK';
    if (!current() || (this.view.retryAt !== null && this.port.now() < this.view.retryAt)) return null;

    const abort = new AbortController();
    const result = Promise.resolve().then(() => abort.signal.aborted
      ? { kind: 'unobserved' } as const : this.port.resolve(token, abort.signal))
      .catch(() => ({ kind: 'unobserved' } as const));
    let finish!: () => void;
    const done = new Promise<void>((resolve) => { finish = resolve; });
    const request = { abort, done };
    this.resolution = request;
    this.update({ checkingItem: itemId });
    try {
      const resolved = await result;
      if (!current() || abort.signal.aborted) return null;
      if (resolved.kind === 'problem' && resolved.status === 429) {
        this.update({ message: '장소 확인 요청이 많아요. 잠시 후 다시 시도해 주세요.', retryAt: resolved.retryAt ?? this.port.now() + 1_000 });
        return null;
      }
      if (resolved.kind !== 'success') {
        if (resolved.kind === 'inactive' || (resolved.kind === 'problem' && (
          [401, 403, 409, 410].includes(resolved.status) ||
          ['PLACE_DATA_RIGHTS_UNAVAILABLE', 'PLACE_CAPABILITY_UNAVAILABLE', 'PLACE_CONTRACT_RETIRED'].includes(resolved.code)
        ))) {
          this.invalidated = true;
          this.prepared.clear();
          this.update({ phase: 'error', message: '장소 정보를 다시 확인하려면 목록을 다시 불러와 주세요.' });
          return null;
        }
        return 'NOT_ATTEMPTED';
      }
      const value = resolved.value;
      if (value.state !== 'READY') {
        this.outcome(itemId, 'NEEDS_CHECK');
        return 'NEEDS_CHECK';
      }
      const knownEpoch = this.owner?.dataEpoch ?? this.preparedEpoch;
      if (knownEpoch != null && value.dataEpoch !== knownEpoch) {
        this.invalidated = true;
        this.prepared.clear();
        this.update({ phase: 'error', message: '장소 정보가 바뀌었어요. 목록을 다시 불러와 주세요.' });
        return null;
      }
      const key = await this.port.createKey();
      if (!current() || abort.signal.aborted) return null;
      if (this.owner?.dataEpoch != null && value.dataEpoch !== this.owner.dataEpoch) {
        this.invalidated = true;
        this.prepared.clear();
        this.update({ phase: 'error', message: '장소 정보가 바뀌었어요. 목록을 다시 불러와 주세요.' });
        return null;
      }
      this.preparedEpoch = value.dataEpoch;
      this.prepared.set(itemId, Object.freeze({
        row: Object.freeze({ itemId, idempotencyKey: key,
          saveAuthorizationToken: value.saveAuthorizationToken, saveRequest: value.saveRequest }),
        expiresAt: Date.parse(value.expiresAt),
      }));
      return 'READY';
    } finally {
      this.resolution = null;
      finish();
      if (this.owns(generation) && this.view.snapshot?.snapshotId === snapshotId) {
        this.update({ checkingItem: null });
      }
      if (abort.signal.aborted || this.view.snapshot?.snapshotId !== snapshotId) this.prefetch();
    }
  }

  private prefetch() {
    if (this.prefetchTimer !== null || !this.view.open || this.view.phase !== 'list' || this.busy) return;
    this.prefetchTimer = setTimeout(() => {
      this.prefetchTimer = null;
      this.startPrefetch();
    }, 0);
  }

  private startPrefetch() {
    const snapshot = this.view.snapshot;
    if (snapshot === null || !this.canDispatch(this.generation) || this.busy || this.resolution !== null ||
        this.view.phase !== 'list' || Date.parse(snapshot.expiresAt) <= this.port.now() ||
        (this.view.retryAt !== null && this.port.now() < this.view.retryAt)) return;
    const eligible = snapshot.items.filter((item) => item.itemToken !== null &&
      !this.prefetched.has(item.itemId) && !this.prepared.has(item.itemId) && this.view.outcomes[item.itemId] !== 'NEEDS_CHECK');
    const selected = eligible.find((item) => this.view.selected.includes(item.itemId));
    const item = selected ?? (this.prefetched.size < MAX_PREFETCH ? eligible[0] : undefined);
    if (item === undefined || item.itemToken === null) return;
    if (selected === undefined) this.prefetched.add(item.itemId);
    const generation = this.generation;
    void this.prepare(item.itemId, item.itemToken, snapshot.snapshotId)
      .then((state) => {
        if (!this.owns(generation)) return;
        if (state === 'NOT_ATTEMPTED') this.prefetched.add(item.itemId);
        if (state !== null) this.prefetch();
      })
      .catch(() => { /* The save action can retry a failed preparation. */ });
  }

  private outcome(itemId: string, value: RowOutcome) {
    this.update({ outcomes: { ...this.view.outcomes, [itemId]: value } });
  }

  private canDispatch(generation: number) {
    return this.owns(generation) && this.view.open && this.foreground && !this.stopped && !this.invalidated;
  }

  private async send(rows: readonly PreparedRow[], generation: number): Promise<boolean> {
    if (!this.owns(generation) || !this.view.open || !this.foreground || this.stopped ||
        (this.invalidated && this.unknown.size === 0)) return false;
    const previouslyUnknown = new Set(this.unknown.keys());
    for (const entry of rows) this.unknown.set(entry.row.itemId, entry);
    let result: NativeNaverImportResponse<NaverImportSaveResult[]>;
    this.requestInFlight = true;
    try {
      result = await this.port.save(rows.map((entry) => entry.row), new AbortController().signal);
    } catch {
      result = { kind: 'unobserved' };
    } finally {
      this.requestInFlight = false;
    }
    if (!this.owns(generation)) return false;
    if (result.kind !== 'success') {
      // A response can be replaced by an auth error after the server commits.
      // Only an authoritative row receipt settles an already dispatched row.
      for (const entry of rows) this.outcome(entry.row.itemId, 'UNKNOWN');
      if (result.kind === 'problem' && result.retryAt !== null) this.update({ retryAt: result.retryAt });
      return false;
    }
    let canContinue = true;
    for (const entry of result.value) {
      if (entry.state === 'NOT_ATTEMPTED' && previouslyUnknown.has(entry.itemId)) {
        this.outcome(entry.itemId, 'UNKNOWN');
        canContinue = false;
        continue;
      }
      this.outcome(entry.itemId, entry.state);
      if (entry.state !== 'UNKNOWN') this.unknown.delete(entry.itemId);
      if (entry.state !== 'UNKNOWN' && entry.state !== 'NOT_ATTEMPTED') this.prepared.delete(entry.itemId);
      if (entry.state === 'UNKNOWN' || entry.state === 'NOT_ATTEMPTED' ||
          (entry.state === 'REJECTED' && ['EPOCH_CHANGED', 'PLACE_DATA_EPOCH_EXPIRED', 'IMPORT_ACCESS_DENIED', 'TOKEN_INVALID'].includes(entry.reason))) {
        canContinue = false;
      }
      if (entry.state === 'REJECTED' && ['IMPORT_ACCESS_DENIED', 'TOKEN_INVALID'].includes(entry.reason)) {
        this.invalidated = true;
        this.prepared.clear();
        this.update({ message: '장소 정보를 다시 확인하려면 목록을 다시 불러와 주세요.' });
      }
    }
    if (this.invalidated && this.unknown.size === 0) this.update({ phase: 'error' });
    const saved = result.value.filter((entry) => entry.state === 'SAVED' || entry.state === 'ALREADY_SAVED');
    if (saved.length > 0) this.port.saved(saved);
    return canContinue;
  }

  async save() {
    this.syncOwner();
    if (!this.view.open || !this.foreground || this.owner === null || this.busy || this.requestInFlight ||
        (this.view.phase !== 'list' && this.view.phase !== 'result')) return;
    const snapshot = this.view.snapshot;
    if (snapshot === null || snapshot.selectionScope === 'NONE' || this.view.selected.length === 0 ||
        (this.invalidated && this.unknown.size === 0)) return;
    const generation = this.generation;
    const waitingForQuota = this.view.retryAt !== null && this.port.now() < this.view.retryAt;
    if (this.prefetchTimer !== null) {
      clearTimeout(this.prefetchTimer);
      this.prefetchTimer = null;
    }
    this.busy = true;
    this.stopped = false;
    this.update({ phase: 'saving', ...(waitingForQuota ? {} : { message: null, retryAt: null }) });
    try {
      if (this.unknown.size > 0) {
        if (waitingForQuota) return;
        // Replay only the original unresolved rows, including their original keys and proofs.
        await this.send([...this.unknown.values()], generation);
        return;
      }
      if (Date.parse(snapshot.expiresAt) <= this.port.now()) {
        if (this.owns(generation)) this.update({ phase: 'error', message: '목록이 만료됐어요. 다시 불러와 주세요.' });
        return;
      }
      const ids = new Set(this.view.selected);
      let buffer: PreparedRow[] = [];
      let firstReadyAt = 0;
      const flush = async () => {
        if (buffer.length === 0) return true;
        const rows = buffer;
        buffer = [];
        const valid = rows.filter((entry) => entry.expiresAt > this.port.now());
        for (const entry of rows) {
          if (entry.expiresAt <= this.port.now()) {
            this.prepared.delete(entry.row.itemId);
            this.outcome(entry.row.itemId, 'NOT_ATTEMPTED');
          }
        }
        return valid.length === 0 || await this.send(valid, generation);
      };
      const pending = snapshot.items.filter((item) => ids.has(item.itemId) && item.itemToken !== null &&
        !['SAVED', 'ALREADY_SAVED', 'NEEDS_CHECK'].includes(this.view.outcomes[item.itemId] ?? ''));
      const ready = new Set<string>();
      for (const item of pending) {
        const entry = this.prepared.get(item.itemId);
        if (entry === undefined || entry.expiresAt <= this.port.now()) continue;
        if (buffer.length === NAVER_IMPORT_LIMITS.batch && !await flush()) return;
        buffer.push(entry);
        ready.add(item.itemId);
      }
      if (!await flush() || waitingForQuota || !this.canDispatch(generation)) return;
      for (const item of pending) {
        if (ready.has(item.itemId) || item.itemToken === null) continue;
        if (!this.canDispatch(generation)) break;
        if (buffer.length > 0 && (buffer.length >= NAVER_IMPORT_LIMITS.batch ||
            this.port.now() - firstReadyAt >= BUFFER_MS ||
            buffer.some((entry) => entry.expiresAt - this.port.now() <= MIN_PROOF_MS))) {
          if (!await flush() || !this.canDispatch(generation)) return;
        }
        this.update({ currentItem: item.itemId });
        const prepared = await this.prepare(item.itemId, item.itemToken, snapshot.snapshotId);
        if (!this.canDispatch(generation)) return;
        if (prepared === null) {
          await flush();
          return;
        }
        const entry = this.prepared.get(item.itemId);
        if (prepared === 'READY' && entry !== undefined) {
          if (buffer.length === 0) firstReadyAt = this.port.now();
          buffer.push(entry);
        } else if (prepared === 'NOT_ATTEMPTED') this.outcome(item.itemId, 'NOT_ATTEMPTED');
      }
      if (this.canDispatch(generation)) await flush();
    } catch {
      if (this.owns(generation)) this.update({ message: '저장하지 못한 장소를 다시 확인해 주세요.' });
    } finally {
      if (this.owns(generation)) {
        this.busy = false;
        for (const id of this.view.selected) {
          if (this.view.outcomes[id] === undefined) this.outcome(id, 'NOT_ATTEMPTED');
        }
        if (this.getSnapshot().phase !== 'error') this.update({ phase: 'result', currentItem: null });
        if (!this.view.open && this.unknown.size === 0) this.clear();
      }
    }
  }
}
