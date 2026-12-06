import type { SavedPlaceVisitRecordRequestResult } from '../auth';

export interface VisitRecordPort {
  onVisitRecorded?(): void;
  request(
    cardId: string,
    key: string,
    signal: AbortSignal,
  ): Promise<SavedPlaceVisitRecordRequestResult>;
  newKey(): Promise<string>;
  currentEpoch(): number;
}
export type VisitRecordPresentation = Readonly<{
  phase: 'idle' | 'pending' | 'retry' | 'success' | 'error';
  message: string | null;
  locationVisit?: boolean;
  noticeRevision?: number;
  readPhase?: 'loading' | 'ready' | 'failed';
  visitState?: import('@pinpop/shared').ClientLocationVisitState;
  settingsTarget?: 'app' | 'os';
}>;
const initial = (): VisitRecordPresentation => ({ phase: 'idle', message: null });

/** Receipt identity survives leaving a detail, but only inside this authenticated owner. */
export class NativeVisitRecordSession {
  private readonly records = new Map<string, NativeVisitRecorder>();
  private disposed = false;
  constructor(
    readonly epoch: number,
    private port: VisitRecordPort,
  ) {}
  updatePort(port: VisitRecordPort) {
    this.port = port;
  }
  forCard(cardId: string) {
    if (this.disposed) throw new Error('Disposed visit session');
    let recorder = this.records.get(cardId);
    if (!recorder) {
      recorder = new NativeVisitRecorder(cardId, this.epoch, {
        request: (...args) => this.port.request(...args),
        newKey: () => this.port.newKey(),
        currentEpoch: () => this.port.currentEpoch(),
        onVisitRecorded: () => this.port.onVisitRecorded?.(),
      });
      this.records.set(cardId, recorder);
    }
    return recorder;
  }
  pause() {
    this.records.forEach((record) => record.activate(false));
  }
  dispose() {
    this.disposed = true;
    this.records.forEach((record) => record.dispose());
    this.records.clear();
  }
}
export class NativeVisitRecorder {
  private state = initial();
  private readonly listeners = new Set<() => void>();
  private key: string | null = null;
  private write: AbortController | null = null;
  private generation = 0;
  private active = false;
  private disposed = false;
  private onChanged: (() => void) | undefined;
  constructor(
    private cardId: string,
    readonly epoch: number,
    private port: VisitRecordPort,
  ) {}
  snapshot = () => this.state;
  subscribe = (fn: () => void) => {
    this.listeners.add(fn);
    return () => {
      this.listeners.delete(fn);
    };
  };
  private owns(signal?: AbortSignal) {
    return (
      !this.disposed && this.active && !signal?.aborted && this.port.currentEpoch() === this.epoch
    );
  }
  private publish(state: VisitRecordPresentation) {
    if (!this.disposed) {
      this.state = state;
      this.listeners.forEach((fn) => fn());
    }
  }
  activate(active: boolean, onChanged?: () => void) {
    this.onChanged = onChanged;
    if (this.active === active) return;
    this.active = active;
    if (!active) {
      this.generation++;
      this.write?.abort();
      this.write = null;
      if (this.key)
        this.publish({
          phase: 'retry',
          message: '방문 기록 결과가 미확인이에요. 같은 요청으로 다시 확인해 주세요.',
        });
      else this.publish(initial());
    }
  }
  record = async () => {
    if (!this.owns() || this.state.phase === 'pending') return;
    if (!this.key) {
      const generation = ++this.generation;
      this.publish({ phase: 'pending', message: null });
      try {
        const key = await this.port.newKey();
        if (!this.owns() || generation !== this.generation) return;
        this.key = key;
      } catch {
        if (this.owns() && generation === this.generation)
          this.publish({ phase: 'error', message: '방문 기록 요청을 준비하지 못했어요.' });
        return;
      }
    }
    const key = this.key;
    const write = new AbortController();
    this.write = write;
    this.publish({ phase: 'pending', message: null });
    try {
      const result = await this.port.request(this.cardId, key, write.signal);
      if (!this.owns(write.signal) || this.write !== write) return;
      if (result.kind === 'success') {
        this.key = null;
        this.publish({
          phase: 'success',
          message:
            '직접 기록한 방문이에요. GPS 인증은 아니에요. 카카오 장소의 첫 방문 보상은 탐험에서 확인해 주세요.',
        });
        try { this.port.onVisitRecorded?.(); } catch { /* Observation cannot change the receipt. */ }
        this.onChanged?.();
      } else if (
        result.kind !== 'problem' ||
        result.problem.retryable ||
        result.problem.status >= 500
      ) {
        this.publish({
          phase: 'retry',
          message: '방문 기록 결과가 미확인이에요. 같은 요청으로 다시 확인해 주세요.',
        });
      } else {
        this.key = null;
        this.publish({
          phase: 'error',
          message:
            result.problem.code === 'VISIT_IDEMPOTENCY_CONFLICT'
              ? '이미 사용된 요청이에요. 방문 여부를 확인한 뒤 새로 기록해 주세요.'
              : '방문을 기록하지 못했어요. 장소와 방문 횟수를 다시 확인해 주세요.',
        });
      }
    } catch {
      if (this.owns(write.signal))
        this.publish({
          phase: 'retry',
          message: '방문 기록 결과가 미확인이에요. 같은 요청으로 다시 확인해 주세요.',
        });
    }
  };
  dispose() {
    this.active = false;
    this.write?.abort();
    this.key = null;
    this.generation++;
    this.disposed = true;
    this.listeners.clear();
  }
}
