import { exact } from '@pinpop/shared/support';
import type { CommunicationOwner, WebCommunicationPort, WebCommunicationResult } from '../auth';

const PAGE_SIZE = 50;
const publicId = /^[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/u;
const version = /^[0-9a-f]{64}$/u;
export const photoRepairReasons = {
  STALE_SELECTION: '장소 정보가 바뀌었어요.',
  PHOTO_PRESENT: '이미 사진이 있어요.',
  SOURCE_NOT_ALLOWED: '현재 출처에서 사진을 가져올 수 없어요.',
  ALREADY_RUNNING: '이미 처리 중인 작업이 있어요.',
  COOLDOWN: '재시도 대기 중이에요.',
  ADMISSION_DISABLED: '현재 사진 수집 접수를 중지했어요.',
  WORKER_UNAVAILABLE: '사진 처리 서버가 준비되지 않았어요.',
  BUDGET_UNAVAILABLE: '사용 가능한 예산이 없어요.',
  GLOBAL_CAPACITY: '전역 접수 한도에 도달했어요.',
} as const;
type Reason = keyof typeof photoRepairReasons;

export type Candidate = Readonly<{
  publicPlaceId: string;
  name: string | null;
  address: string | null;
  selectionVersion: string;
}>;
export type Outcome = Readonly<{
  publicPlaceId: string;
  status: 'ACCEPTED' | 'SKIPPED';
  reason: Reason | null;
  retryAt: string | null;
}>;
type PhotoState = Readonly<{
  allowed: boolean;
  loading: boolean;
  items: readonly Candidate[];
  nextCursor: string | null;
  selected: readonly Candidate[];
  confirm: boolean;
  running: boolean;
  pending: readonly Candidate[];
  uncertainCount: number;
  outcomes: readonly (Outcome & { name: string | null; address: string | null })[];
  error: string | null;
}>;
const initial = (): PhotoState => ({
  allowed: false, loading: false, items: [], nextCursor: null, selected: [], confirm: false,
  running: false, pending: [], uncertainCount: 0, outcomes: [], error: null,
});

function candidatePage(value: unknown, cursor: string | null) {
  const { items, nextCursor } = exact(value, ['items', 'nextCursor']);
  if (!Array.isArray(items) || items.length > PAGE_SIZE) throw new Error('Invalid photo-repair page');
  let previous = cursor;
  const candidates = items.map((entry: unknown): Candidate => {
    const row = exact(entry, ['publicPlaceId', 'name', 'address', 'selectionVersion']);
    const { publicPlaceId, name, address, selectionVersion } = row;
    if (typeof publicPlaceId !== 'string' || !publicId.test(publicPlaceId) ||
      (previous !== null && publicPlaceId <= previous) ||
      (name !== null && (typeof name !== 'string' || !name.trim() || name.length > 1024)) ||
      (address !== null && (typeof address !== 'string' || !address.trim() || address.length > 1024)) ||
      ((name === null) !== (address === null)) ||
      typeof selectionVersion !== 'string' || !version.test(selectionVersion))
      throw new Error('Invalid photo-repair candidate');
    previous = publicPlaceId;
    return { publicPlaceId, name, address, selectionVersion };
  });
  if (nextCursor !== null && (typeof nextCursor !== 'string' || !publicId.test(nextCursor) ||
    (cursor !== null && nextCursor <= cursor) || (previous !== null && nextCursor < previous)))
    throw new Error('Invalid photo-repair page cursor');
  return { items: candidates, nextCursor: nextCursor as string | null };
}

function outcomes(value: unknown, chunk: readonly Candidate[]): Outcome[] {
  const { items } = exact(value, ['items']);
  if (!Array.isArray(items) || items.length !== chunk.length)
    throw new Error('Invalid photo-repair result count');
  return items.map((entry: unknown, index): Outcome => {
    const { publicPlaceId, status, reason, retryAt } = exact(entry, ['publicPlaceId', 'status', 'reason', 'retryAt']);
    if (typeof publicPlaceId !== 'string' || publicPlaceId !== chunk[index]?.publicPlaceId)
      throw new Error('Invalid photo-repair result target');
    if (status === 'ACCEPTED' && reason === null && retryAt === null)
      return { publicPlaceId, status, reason, retryAt };
    if (status !== 'SKIPPED' || typeof reason !== 'string' || !Object.hasOwn(photoRepairReasons, reason))
      throw new Error('Invalid photo-repair result');
    if (reason === 'COOLDOWN'
      ? typeof retryAt !== 'string' || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/u.test(retryAt)
        || !Number.isFinite(Date.parse(retryAt))
      : retryAt !== null)
      throw new Error('Invalid photo-repair retry time');
    return { publicPlaceId, status, reason: reason as Reason, retryAt: retryAt as string | null };
  });
}

function denied(result: WebCommunicationResult) {
  return result.kind === 'response' && (result.status === 403 || result.status === 404);
}

export class PhotoRepairController {
  private state = initial();
  private readonly listeners = new Set<() => void>();
  private visible = false;
  private request: AbortController | null = null;
  private chunkKey: string | null = null;
  private disposed = false;

  constructor(private readonly port: WebCommunicationPort, private readonly owner: CommunicationOwner) {}

  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };
  locked = () => this.state.running || this.state.pending.length > 0;

  private owns() { return !this.disposed && this.port.checkOwner(this.owner); }
  private current(signal: AbortController) {
    return this.owns() && this.visible && this.request === signal && !signal.signal.aborted;
  }
  private publish(patch: Partial<PhotoState>) {
    if (!this.owns()) return;
    this.state = { ...this.state, ...patch };
    this.listeners.forEach((listener) => listener());
  }

  setVisible(visible: boolean) {
    if (visible === this.visible) return;
    this.visible = visible;
    if (visible) {
      if (!this.locked()) void this.load(null);
      return;
    }
    this.request?.abort();
    this.request = null;
    this.publish({ loading: false, running: false, confirm: false });
  }

  dispose() {
    this.setVisible(false);
    this.disposed = true;
    this.state = initial();
    this.chunkKey = null;
    this.listeners.clear();
  }

  refresh = () => this.load(null);
  more = () => this.state.nextCursor === null ? undefined : this.load(this.state.nextCursor);

  private async load(cursor: string | null) {
    if (!this.visible || !this.owns() || this.request || this.locked()) return;
    const request = new AbortController();
    this.request = request;
    this.publish({ loading: true, error: this.state.allowed ? null : this.state.error });
    try {
      const result = await this.port.request({ kind: 'operator-photo-repairs', cursor }, request.signal, this.owner);
      if (!this.current(request)) return;
      if (denied(result)) {
        this.publish(initial());
        return;
      }
      if (result.kind !== 'response' || result.status !== 200) {
        const retryable = result.kind === 'response' ? result.status === 503
          : result.kind === 'transport' && (result.reason === 'network' || result.reason === 'timeout');
        if (this.state.allowed || retryable) throw new Error('Photo-repair list unavailable');
        // An unavailable route can return the framework's default 404 as a contract error.
        this.publish({ error: null });
        return;
      }
      const page = candidatePage(result.body, cursor);
      this.publish({ allowed: true, items: page.items, nextCursor: page.nextCursor, error: null });
    } catch {
      if (this.current(request)) this.publish({ error: '사진 복구 목록을 불러오지 못했어요.' });
    } finally {
      if (this.current(request)) {
        this.request = null;
        this.publish({ loading: false });
      }
    }
  }

  toggle(id: string) {
    if (!this.state.allowed || this.locked() || this.state.confirm) return;
    const item = this.state.items.find((candidate) => candidate.publicPlaceId === id);
    if (!item) return;
    const selected = this.state.selected;
    this.publish({ selected: selected.some((candidate) => candidate.publicPlaceId === id)
      ? selected.filter((candidate) => candidate.publicPlaceId !== id) : [...selected, item] });
  }

  ask = () => {
    if (this.state.allowed && this.state.selected.length && !this.locked() && !this.state.loading)
      this.publish({ confirm: true });
  };
  cancel = () => this.publish({ confirm: false });
  submit = () => {
    if (!this.state.confirm || !this.visible || !this.owns() || this.locked()) return;
    this.publish({ confirm: false, pending: this.state.selected, selected: [], outcomes: [] });
    return this.resume();
  };

  resume = async () => {
    if (!this.visible || !this.owns() || !this.state.allowed || this.request || !this.state.pending.length) return;
    const request = new AbortController();
    this.request = request;
    this.publish({ running: true, error: null });
    try {
      while (this.state.pending.length && this.current(request)) {
        const chunk = this.state.pending.slice(0, PAGE_SIZE);
        const key = this.chunkKey ?? await this.port.createKey(this.owner);
        if (!this.current(request)) return;
        this.chunkKey = key;
        this.publish({ uncertainCount: chunk.length });
        const body = JSON.stringify({ selections: chunk.map(({ publicPlaceId, selectionVersion }) =>
          ({ publicPlaceId, selectionVersion })) });
        const result = await this.port.request({
          kind: 'operator-photo-repair-submit', body, key,
        }, request.signal, this.owner);
        if (!this.current(request)) return;
        if (denied(result)) {
          this.chunkKey = null;
          this.publish(initial());
          return;
        }
        if (result.kind === 'response' && (result.status === 400 || result.status === 409)) {
          this.chunkKey = null;
          this.publish({ pending: [], uncertainCount: 0, error: '이전 요청을 이어갈 수 없어요. 목록을 갱신해 다시 선택해 주세요.' });
          return;
        }
        if (result.kind !== 'response' || result.status !== 200) throw new Error('Photo-repair outcome unknown');
        const results = outcomes(result.body, chunk).map((row, i) => ({
          ...row, name: chunk[i]!.name, address: chunk[i]!.address,
        }));
        this.chunkKey = null;
        this.publish({ pending: this.state.pending.slice(chunk.length), uncertainCount: 0, outcomes: [...this.state.outcomes, ...results] });
      }
    } catch {
      if (this.current(request))
        this.publish({ error: '요청 결과를 확인하지 못했어요. 같은 요청으로 이어서 확인해 주세요.' });
    } finally {
      if (this.current(request)) {
        this.request = null;
        this.publish({ running: false });
      }
    }
  };
}
