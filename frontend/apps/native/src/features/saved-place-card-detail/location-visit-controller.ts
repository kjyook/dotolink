import type {ClientLocationVisitResponse, ClientLocationVisitState} from '@pinpop/shared';
import type {
  SavedPlaceLocationVisitRequest,
  SavedPlaceLocationVisitResponse,
  SavedPlaceVisitLocation,
  SavedPlaceVisitStateV2Response,
} from '@pinpop/shared/saved-place-visit-v2';
import type { MapVisitResult } from '../auth';
import type { VisitRecordPresentation } from './visit-record-controller';

export interface LocationVisitPort {
  onVisitRecorded?(): void;
  currentEpoch(): number;
  newKey(): Promise<string>;
  read(
    cardId: string,
    signal: AbortSignal,
  ): Promise<MapVisitResult<ClientLocationVisitState>>;
  request(
    cardId: string,
    body: SavedPlaceLocationVisitRequest,
    key: string,
    signal: AbortSignal,
  ): Promise<MapVisitResult<ClientLocationVisitResponse>>;
  acquire(
    signal: AbortSignal,
  ): Promise<
    { kind: 'success'; location: SavedPlaceVisitLocation } | { kind: 'failure'; reason: string }
  >;
  settings(target: 'app' | 'os'): void | Promise<void>;
  changed(): void;
  now?(): number;
  canRetainPermissionIntent?(): boolean;
}
const messages: Record<string, string> = {
  'app-off': '방문 도장을 찍으려면 앱에서 위치 사용을 켜 주세요.',
  'os-denied': '방문 도장을 찍으려면 위치 권한이 필요해요.',
  stale: '현재 위치를 다시 확인해 주세요.',
  inaccurate: '위치가 정확하지 않아요. 정확한 위치를 켜고 다시 시도해 주세요.',
  VISIT_ALREADY_RECORDED_TODAY: '오늘은 이미 방문 도장을 찍었어요.',
  VISIT_OUTSIDE_RADIUS: '장소에서 200m 이내에서 방문 도장을 찍을 수 있어요.',
  VISIT_LOCATION_STALE: '현재 위치를 다시 확인해 주세요.',
  VISIT_LOCATION_INACCURATE: '위치가 정확하지 않아요. 정확한 위치를 켜고 다시 시도해 주세요.',
  VISIT_LOCATION_REQUIRED: '위치 확인이 가능한 최신 앱에서 방문 도장을 찍어 주세요.',
  VISIT_DESTINATION_UNAVAILABLE: '이 장소의 위치를 확인할 수 없어 도장을 찍을 수 없어요.',
};
export class NativeLocationVisitSession {
  private records = new Map<string, NativeLocationVisitRecorder>();
  private disposed = false;
  constructor(
    readonly epoch: number,
    private port: LocationVisitPort,
  ) {}
  updatePort(port: LocationVisitPort) {
    this.port = port;
  }
  forCard(cardId: string) {
    if (this.disposed) throw new Error('Disposed visit session');
    let r = this.records.get(cardId);
    if (!r) {
      r = new NativeLocationVisitRecorder(cardId, this.epoch, () => this.port);
      this.records.set(cardId, r);
    }
    return r;
  }
  pause() {
    this.records.forEach((r) => r.activate(false));
  }
  takePermissionReconfirmation() {
    for (const [id, record] of this.records)
      if (record.consumePermissionReconfirmation()) return id;
    return null;
  }
  dispose() {
    this.disposed = true;
    this.records.forEach((r) => r.dispose());
    this.records.clear();
  }
}
export class NativeLocationVisitRecorder {
  private permissionReconfirmation = false;
  private state: VisitRecordPresentation = {
    phase: 'idle',
    message: null,
    locationVisit: true,
    readPhase: 'loading',
  };
  private listeners = new Set<() => void>();
  private active = false;
  private disposed = false;
  private readAbort: AbortController | null = null;
  private write: AbortController | null = null;
  private frozen: { key: string; body: SavedPlaceLocationVisitRequest } | null = null;
  private generation = 0;
  private changed: (() => void) | undefined;
  private boundaryTimer: ReturnType<typeof setTimeout> | null = null;
  private consumedBoundary: number | null = null;
  constructor(
    private cardId: string,
    readonly epoch: number,
    private port: () => LocationVisitPort,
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
      this.active && !this.disposed && !signal?.aborted && this.port().currentEpoch() === this.epoch
    );
  }
  private publish(p: Partial<VisitRecordPresentation>) {
    if (!this.disposed) {
      this.state = {
        ...this.state,
        ...p,
        noticeRevision: p.message
          ? (this.state.noticeRevision ?? 0) + 1
          : this.state.noticeRevision,
      };
      this.listeners.forEach((fn) => fn());
    }
  }
  activate(active: boolean, changed?: () => void) {
    this.changed = changed;
    if (this.active === active) return;
    this.active = active;
    if (active) {
      if (this.state.message === '권한 확인을 마친 뒤 도장을 다시 눌러 주세요.')
        this.publish({ message: this.state.message });
      void this.refresh();
    } else {
      if (this.boundaryTimer) clearTimeout(this.boundaryTimer);
      this.boundaryTimer = null;
      const interruptedPermission =
        this.state.phase === 'pending' &&
        !this.frozen &&
        this.port().canRetainPermissionIntent?.() === true;
      this.permissionReconfirmation = interruptedPermission;
      this.generation++;
      this.readAbort?.abort();
      this.write?.abort();
      this.write = null;
      this.publish({
        phase: this.frozen ? 'retry' : 'idle',
        message: this.frozen
          ? '방문 기록 결과를 확인하지 못했어요.'
          : interruptedPermission
            ? '권한 확인을 마친 뒤 도장을 다시 눌러 주세요.'
            : null,
        settingsTarget: undefined,
      });
    }
  }
  consumePermissionReconfirmation() {
    const pending = this.permissionReconfirmation;
    this.permissionReconfirmation = false;
    return pending;
  }
  private scheduleBoundary(value: ClientLocationVisitState) {
    if (this.boundaryTimer) clearTimeout(this.boundaryTimer);
    this.boundaryTimer = null;
    if (!this.active || !value.nextEligibleAt) return;
    const boundary = Date.parse(value.nextEligibleAt);
    if (this.consumedBoundary === boundary) return;
    this.boundaryTimer = setTimeout(
      () => {
        this.boundaryTimer = null;
        if (!this.owns()) return;
        this.consumedBoundary = boundary;
        void this.refresh();
      },
      Math.max(0, boundary - (this.port().now?.() ?? Date.now())),
    );
  }
  refresh = async () => {
    if (!this.owns()) return;
    this.readAbort?.abort();
    const abort = new AbortController();
    this.readAbort = abort;
    this.publish({ readPhase: 'loading' });
    try {
      const r = await this.port().read(this.cardId, abort.signal);
      if (!this.owns(abort.signal) || this.readAbort !== abort) return;
      this.publish(
        r.kind === 'success'
          ? { readPhase: 'ready', visitState: r.value }
          : { readPhase: 'failed' },
      );
      if (r.kind === 'success') this.scheduleBoundary(r.value);
    } catch {
      if (this.owns(abort.signal)) this.publish({ readPhase: 'failed' });
    }
  };
  openSettings = async () => {
    const target = this.state.settingsTarget;
    if (!target || !this.owns()) return;
    const generation = this.generation;
    try {
      await this.port().settings(target);
    } catch {
      if (this.owns() && generation === this.generation)
        this.publish({
          phase: 'error',
          message: '설정을 열지 못했어요. 다시 시도해 주세요.',
          settingsTarget: target,
        });
    }
  };
  record = async () => {
    if (!this.owns() || this.state.phase === 'pending') return;
    if (!this.frozen) {
      if (this.state.readPhase !== 'ready') {
        this.publish({ message: '방문 기록을 불러오지 못했어요. 다시 확인해 주세요.' });
        return;
      }
      if (this.state.visitState?.todayRecorded) {
        this.publish({ message: messages.VISIT_ALREADY_RECORDED_TODAY });
        return;
      }
      if (!this.state.visitState?.canRequestLocationVisit) {
        this.publish({ message: '지금은 방문 도장을 찍을 수 없어요. 잠시 후 다시 확인해 주세요.' });
        return;
      }
      const generation = ++this.generation;
      const abort = new AbortController();
      this.write = abort;
      this.publish({ phase: 'pending', message: '위치 확인 중', settingsTarget: undefined });
      try {
        const sample = await this.port().acquire(abort.signal);
        if (!this.owns(abort.signal) || generation !== this.generation) return;
        if (sample.kind === 'failure') {
          this.publish({
            phase: 'error',
            message:
              messages[sample.reason] ?? '현재 위치를 확인하지 못했어요. 다시 시도해 주세요.',
            settingsTarget:
              sample.reason === 'app-off'
                ? 'app'
                : sample.reason === 'os-denied'
                  ? 'os'
                  : undefined,
          });
          return;
        }
        const key = await this.port().newKey();
        if (!this.owns(abort.signal) || generation !== this.generation) return;
        this.frozen = { key, body: { completionMethod: 'LOCATION', location: sample.location } };
      } catch {
        if (this.owns(abort.signal))
          this.publish({
            phase: 'error',
            message: '현재 위치를 확인하지 못했어요. 다시 시도해 주세요.',
          });
        return;
      } finally {
        if (this.write === abort) this.write = null;
      }
    }
    if (!this.frozen || !this.owns()) return;
    const attempt = this.frozen;
    const replay = this.state.phase === 'retry';
    const abort = new AbortController();
    this.write = abort;
    this.publish({ phase: 'pending', message: '방문 기록 중' });
    try {
      const r = await this.port().request(this.cardId, attempt.body, attempt.key, abort.signal);
      if (!this.owns(abort.signal) || this.write !== abort) return;
      if (r.kind === 'success') {
        this.frozen = null;
        this.publish({
          phase: 'success',
          message: replay ? '방문 기록을 확인했어요' : '방문을 기록했어요',
        });
        try { this.port().onVisitRecorded?.(); } catch { /* Observation cannot change the receipt. */ }
        if (this.changed) this.changed();
        else this.port().changed();
        void this.refresh();
      } else if (r.kind === 'problem' && r.problem.status < 500) {
        this.frozen = null;
        this.publish({
          phase: 'error',
          message: messages[r.problem.code] ?? '방문을 기록하지 못했어요. 다시 확인해 주세요.',
        });
        void this.refresh();
      } else this.publish({ phase: 'retry', message: '방문 기록 결과를 확인하지 못했어요.' });
    } catch {
      if (this.owns(abort.signal))
        this.publish({ phase: 'retry', message: '방문 기록 결과를 확인하지 못했어요.' });
    } finally {
      if (this.write === abort) this.write = null;
    }
  };
  dispose() {
    this.activate(false);
    this.disposed = true;
    this.frozen = null;
    this.state = { phase: 'idle', message: null };
    this.listeners.clear();
  }
}
