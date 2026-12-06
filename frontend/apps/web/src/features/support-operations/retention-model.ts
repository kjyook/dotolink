import { parseOperatorCapabilities } from '@pinpop/shared/support';
import {
  parseRetentionBatchList,
  parseRetentionBatchReceipt,
  parseRetentionPreview,
  parseRetentionPreviewRequest,
  type RetentionBatch,
  type RetentionBatchReceipt,
  type RetentionPreview,
  type RetentionPreviewRequest,
} from '@pinpop/shared/retention-notification';
import type { CommunicationOwner, PrivateCommunicationRequest, WebCommunicationPort, WebCommunicationResult } from '../auth';

type Operation = 'history' | 'preview' | 'confirm';
type Attempt = Readonly<{ previewId: string; key: string }>;
type Flight = Readonly<{ controller: AbortController }>;

export type RetentionOperationsState = Readonly<{
  draft: RetentionPreviewRequest;
  history: readonly RetentionBatch[] | null;
  preview: RetentionPreview | null;
  receipt: RetentionBatchReceipt | null;
  operation: Operation | null;
  retry: boolean;
  writesUnavailable: boolean;
  error: string | null;
}>;

const emptyDraft = (): RetentionPreviewRequest => ({ audience: 'SELF_TEST', title: '', body: '' });
const initial = (): RetentionOperationsState => ({
  draft: emptyDraft(), history: null, preview: null, receipt: null,
  operation: null, retry: false, writesUnavailable: true, error: null,
});
const unknownConfirmation = '발송 접수 결과를 확인하지 못했어요. 같은 요청으로 접수 결과를 다시 확인해 주세요.';
const unavailable = '지금은 푸시 알림을 접수할 수 없어요. 발송 이력을 새로고침한 뒤 다시 확인해 주세요.';
const currentMessage = ({ audience, title, body }: RetentionPreviewRequest) => {
  if (/[\p{Cc}\p{Cs}\u2028\u2029]/u.test(title) || /[\p{Cc}\p{Cs}\u2028\u2029]/u.test(body)) return null;
  return parseRetentionPreviewRequest({ audience, title: title.trim(), body: body.trim() });
};

function knownWriteError(status: number, audience: RetentionPreviewRequest['audience']): string | null {
  switch (status) {
    case 400:
      return '알림 내용을 확인하고 다시 미리보기 해 주세요.';
    case 409:
      return '발송 시간이 바뀌었거나 진행 중인 발송이 있어요. 다시 미리보기 해 주세요.';
    case 410:
      return '미리보기 시간이 지났어요. 다시 미리보기 해 주세요.';
    case 422:
      return audience === 'SELF_TEST'
        ? '지금 발송할 수 있는 본인 iOS 기기가 없어요.'
        : '발송 대상이 없거나 500명을 초과했어요.';
    default:
      return null;
  }
}

export class RetentionOperationsController {
  private state = initial();
  private readonly listeners = new Set<() => void>();
  private permitted = false;
  private foreground = false;
  private open = false;
  private active = false;
  private flight: Flight | null = null;
  private attempt: Attempt | null = null;

  constructor(
    private readonly port: WebCommunicationPort,
    private readonly owner: CommunicationOwner,
    private readonly onPermissionLost: () => void,
  ) {}

  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };
  dirty = () => this.state.draft.title !== '' || this.state.draft.body !== '';
  locked = () => this.state.operation === 'confirm' || this.attempt !== null;

  setAuthority(permitted: boolean, foreground: boolean) {
    if (this.permitted === permitted && this.foreground === foreground) return;
    this.permitted = permitted;
    this.foreground = foreground;
    if (!permitted) this.reset();
    this.syncActive();
  }
  setOpen(open: boolean) {
    this.open = open;
    this.syncActive();
  }
  dispose() {
    this.permitted = false;
    this.open = false;
    this.active = false;
    this.reset();
    this.listeners.clear();
  }
  private syncActive() {
    const active = this.open && this.foreground && this.permitted;
    if (this.active === active) return;
    this.active = active;
    if (active) {
      void this.refresh();
    } else if (this.flight !== null) {
      this.cancelFlight();
      this.publish({
        operation: null, retry: this.attempt !== null,
        ...(this.attempt === null ? {} : { error: unknownConfirmation }),
      });
    }
  }
  private cancelFlight() {
    const flight = this.flight;
    this.flight = null;
    flight?.controller.abort();
  }
  private reset(error: string | null = null) {
    this.cancelFlight();
    this.attempt = null;
    this.publish({ ...initial(), error });
  }
  private publish(patch: Partial<RetentionOperationsState>) {
    this.state = { ...this.state, ...patch };
    this.listeners.forEach(listener => listener());
  }
  private available() {
    return this.active && this.permitted && this.port.checkOwner(this.owner);
  }
  private current(flight: Flight) {
    return this.flight === flight && !flight.controller.signal.aborted && this.available();
  }
  private request(request: PrivateCommunicationRequest, flight: Flight) {
    return this.port.request(request, flight.controller.signal, this.owner);
  }
  private denied(result: WebCommunicationResult): boolean {
    if (result.kind !== 'auth' && !(result.kind === 'response' && [401, 403].includes(result.status))) return false;
    if (result.kind === 'response' && result.status === 403) this.revoke();
    else this.reset('로그인 상태를 다시 확인해 주세요.');
    return true;
  }
  private revoke() {
    this.reset();
    this.onPermissionLost();
  }
  private async checkPermission(flight: Flight) {
    const result = await this.request({ kind: 'capabilities' }, flight);
    if (!this.current(flight) || this.denied(result)) return false;
    if (result.kind !== 'response' || result.status !== 200)
      throw new Error('Retention capability unavailable');
    if (parseOperatorCapabilities(result.body).capabilities.includes('announcement.manage')) return true;
    this.revoke();
    return false;
  }
  private async run(operation: Operation, task: (flight: Flight) => Promise<void>) {
    if (!this.available() || this.flight !== null) return;
    const flight: Flight = { controller: new AbortController() };
    this.flight = flight;
    this.publish({ operation, error: null });
    try {
      await task(flight);
    } catch {
      if (this.current(flight)) {
        if (operation === 'history') this.publish({ writesUnavailable: true, error: '발송 이력을 불러오지 못했어요.' });
        else if (operation === 'confirm' && this.attempt !== null)
          this.publish({ retry: true, error: unknownConfirmation });
        else this.publish({ error: '푸시 알림 요청을 완료하지 못했어요. 다시 시도해 주세요.' });
      }
    } finally {
      if (this.current(flight)) {
        this.flight = null;
        this.publish({ operation: null });
      }
    }
  }

  refresh = () => this.run('history', async (flight) => {
    const result = await this.request({ kind: 'operator-retention-batches' }, flight);
    if (!this.current(flight) || this.denied(result)) return;
    const list = result.kind === 'response' && result.status === 200 ? parseRetentionBatchList(result.body) : null;
    if (list === null) {
      this.publish({ writesUnavailable: true, error: result.kind === 'response' && result.status === 503
        ? unavailable : '발송 이력을 불러오지 못했어요.' });
      return;
    }
    this.publish({ history: list.batches, writesUnavailable: false });
  });

  edit(patch: Partial<RetentionPreviewRequest>) {
    if (!this.available() || this.locked() || this.state.operation === 'preview') return;
    this.publish({ draft: { ...this.state.draft, ...patch }, preview: null, receipt: null, error: null });
  }
  cancelPreview = () => {
    if (this.available() && !this.locked()) this.publish({ preview: null, error: null });
  };
  preview = () => {
    if (!this.available() || this.state.writesUnavailable || this.locked() || this.flight !== null) return;
    const message = currentMessage(this.state.draft);
    if (message === null) {
      this.publish({ error: '제목은 1~40자, 본문은 1~120자로 써 주세요. 줄바꿈과 제어 문자는 사용할 수 없어요.' });
      return;
    }
    return this.run('preview', async (flight) => {
      this.publish({ preview: null, receipt: null });
      if (!await this.checkPermission(flight)) return;
      const result = await this.request({ kind: 'operator-retention-preview', message }, flight);
      if (!this.current(flight) || this.denied(result)) return;
      const preview = result.kind === 'response' && result.status === 200 ? parseRetentionPreview(result.body) : null;
      if (preview !== null) {
        this.publish({ preview });
      } else if (result.kind === 'response' && result.status === 503) {
        this.publish({ writesUnavailable: true, error: unavailable });
      } else {
        this.publish({ error: (result.kind === 'response' && knownWriteError(result.status, message.audience))
          || '미리보기를 불러오지 못했어요. 다시 시도해 주세요.' });
      }
    });
  };
  confirm = () => {
    const preview = this.state.preview;
    if (preview === null || (this.state.writesUnavailable && this.attempt === null)) return;
    return this.run('confirm', async (flight) => {
      if (!await this.checkPermission(flight)) return;
      const key = this.attempt?.key ?? await this.port.createKey(this.owner);
      if (!this.current(flight)) return;
      const { previewId } = this.attempt ?? preview;
      this.attempt = { previewId, key };
      const result = await this.request({ kind: 'operator-retention-confirm', confirmation: { previewId }, key }, flight);
      if (!this.current(flight) || this.denied(result)) return;
      const receipt = result.kind === 'response' && result.status === 202 ? parseRetentionBatchReceipt(result.body) : null;
      if (receipt !== null && Date.parse(receipt.opensAt) === Date.parse(preview.opensAt) &&
        Date.parse(receipt.expiresAt) === Date.parse(preview.expiresAt)) {
        this.attempt = null;
        this.flight = null;
        this.publish({ draft: emptyDraft(), preview: null, receipt, operation: null, retry: false });
        void this.refresh();
        return;
      }
      const error = result.kind === 'response' ? knownWriteError(result.status, preview.audience) : null;
      if (error !== null) {
        this.attempt = null;
        this.publish({ preview: null, error, retry: false });
      } else {
        this.publish({ retry: true, error: unknownConfirmation });
      }
    });
  };
}
