import {
  assertCommunicationOrder,
  canonicalSupportMutationPayload,
  descendingText,
  parseCommunicationProblem,
  parseSupportIdempotencyKey,
  parseTicketCreate,
  parseTicketDetailResponse,
  parseTicketListResponse,
  parseTicketReceiptResponse,
  type SupportCategory,
  type SupportDiagnostics,
  type TicketDetail,
  type TicketReceipt,
  type TicketSummary,
} from '@pinpop/shared/support';
import type {
  CommunicationOwner,
  PrivateCommunicationRequest,
  WebCommunicationPort,
  WebCommunicationResult,
} from '../auth';
import { CommunicationReadFlight } from './read-flight';

export type SupportDraft = Readonly<{
  category: SupportCategory;
  title: string;
  body: string;
  diagnostics: boolean;
}>;
export type SupportState = Readonly<{
  open: boolean;
  view: 'compose' | 'receipt' | 'list' | 'detail';
  draft: SupportDraft;
  busy: boolean;
  loading: boolean;
  items: readonly TicketSummary[];
  cursor: string | null;
  detail: TicketDetail | null;
  receipt: TicketReceipt | null;
  error: string | null;
  field: 'title' | 'body' | null;
  uncertain: boolean;
  expired: boolean;
  confirm: 'close' | 'clear' | null;
  retryAt: number;
}>;
export interface WebSupportPort extends WebCommunicationPort {
  now(): number;
  diagnostics(): SupportDiagnostics;
}
const blank = (): SupportDraft => ({ category: 'BUG', title: '', body: '', diagnostics: false });
const initial = (): SupportState => ({
  open: false,
  view: 'compose',
  draft: blank(),
  busy: false,
  loading: false,
  items: [],
  cursor: null,
  detail: null,
  receipt: null,
  error: null,
  field: null,
  uncertain: false,
  expired: false,
  confirm: null,
  retryAt: 0,
});
const unknownCopy = '접수 결과를 확인하지 못했어요. 같은 내용으로 접수 확인을 다시 해 주세요.';
const genericCopy = '불러오지 못했어요. 잠시 후 다시 시도해 주세요.';

export class WebSupportController {
  private state = initial();
  private readonly listeners = new Set<() => void>();
  private disposed = false;
  private presented = true;
  private selection = 0;
  private selectedId: string | null = null;
  private readonly reads = new CommunicationReadFlight();
  private pending: Readonly<{ body: string; key: string }> | null = null;
  private mutation: Promise<void> | null = null;
  private mutationAbort: AbortController | null = null;
  constructor(
    private readonly port: WebSupportPort,
    readonly owner: CommunicationOwner,
  ) {}
  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  owns = () => !this.disposed && this.port.currentOwner() === this.owner;
  private publish(patch: Partial<SupportState>) {
    if (!this.owns()) return;
    this.state = { ...this.state, ...patch };
    for (const listener of this.listeners) listener();
  }
  private cancelRead() {
    this.selection++;
    this.reads.cancel();
  }
  setPresented(presented: boolean) {
    if (this.presented === presented) return;
    this.presented = presented;
    if (!presented) {
      this.cancelRead();
      this.publish({ loading: false });
    } else void this.refresh();
  }
  open() {
    if (!this.port.checkOwner(this.owner)) return;
    this.publish({
      open: true,
      view: this.pending ? 'compose' : this.state.receipt ? 'receipt' : 'compose',
      confirm: null,
      error: this.state.uncertain ? unknownCopy : null,
    });
  }
  dirty = () =>
    this.state.draft.title !== '' ||
    this.state.draft.body !== '' ||
    this.state.draft.diagnostics ||
    this.state.draft.category !== 'BUG';
  locked = () => this.pending !== null || this.state.busy;
  requestClose() {
    if (this.state.confirm !== null) {
      this.cancelConfirm();
      return;
    }
    if (this.pending === null && this.dirty()) {
      this.publish({ confirm: 'close' });
      return;
    }
    this.close();
  }
  close() {
    this.cancelRead();
    this.publish({ open: false, loading: false, confirm: null });
  }
  cancelConfirm() {
    this.publish({ confirm: null });
  }
  back() {
    if (this.state.confirm) this.cancelConfirm();
    else if (this.state.view === 'detail') this.list();
    else this.requestClose();
  }
  requestClear() {
    if (!this.state.busy && (this.pending === null || this.state.expired))
      this.publish({ confirm: 'clear' });
  }
  confirmDiscard() {
    if (
      this.state.busy ||
      this.state.confirm === null ||
      (this.pending !== null && !this.state.expired)
    )
      return;
    const close = this.state.confirm === 'close';
    this.pending = null;
    this.cancelRead();
    this.publish({ ...initial(), open: !close });
  }
  edit(patch: Partial<SupportDraft>) {
    if (!this.presented || !this.port.checkOwner(this.owner) || this.locked()) return;
    this.publish({
      draft: { ...this.state.draft, ...patch },
      error: null,
      field: null,
      receipt: null,
    });
  }
  compose() {
    if (this.pending && !this.state.expired) return;
    this.cancelRead();
    this.publish({ view: 'compose', detail: null, loading: false, error: null, field: null });
  }
  list() {
    if (this.pending && !this.state.expired) return;
    this.selectedId = null;
    this.cancelRead();
    this.publish({ open: true, view: 'list', detail: null, error: null, field: null });
    void this.loadList(null);
  }
  detail(id: string) {
    if (this.pending && !this.state.expired) return;
    this.selectedId = id;
    this.cancelRead();
    this.publish({ view: 'detail', detail: null, error: null });
    void this.loadDetail(id);
  }
  refresh(): Promise<void> {
    if (!this.presented || !this.state.open || !this.owns()) return Promise.resolve();
    if (this.state.view === 'list') return this.loadList(null);
    if (this.state.view === 'detail' && this.selectedId) return this.loadDetail(this.selectedId);
    return Promise.resolve();
  }
  next() {
    if (this.state.view === 'list' && this.state.cursor !== null && !this.state.loading)
      void this.loadList(this.state.cursor);
  }
  private load(
    key: string,
    request: PrivateCommunicationRequest,
    apply: (body: unknown) => Partial<SupportState>,
  ) {
    const selection = this.selection;
    const visible = () =>
      this.presented && this.owns() && this.state.open && selection === this.selection;
    return this.reads.run(key, visible, async (signal) => {
      if (!visible()) return;
      this.publish({ loading: true, error: null });
      try {
        const result = await this.port.request(request, signal, this.owner);
        if (signal.aborted || !visible()) return;
        if (result.kind === 'response' && result.status === 200) this.publish(apply(result.body));
        else if (result.kind === 'response') {
          const problem = parseCommunicationProblem(result.body, result.status);
          this.publish({
            error:
              problem.code === 'NOT_FOUND'
                ? '문의가 없거나 보관 기간이 지났어요.'
                : problem.code === 'FEATURE_UNAVAILABLE'
                  ? '지금은 문의 기능을 이용할 수 없어요.'
                  : genericCopy,
          });
        } else
          this.publish({
            error: result.kind === 'auth' ? '로그인 상태를 확인해 주세요.' : genericCopy,
          });
      } catch {
        if (!signal.aborted && visible()) this.publish({ error: genericCopy });
      } finally {
        if (!signal.aborted && visible()) this.publish({ loading: false });
      }
    });
  }
  private loadList(cursor: string | null) {
    return this.load(
      'list:' + (cursor ?? ''),
      {
        kind: 'tickets',
        query: cursor === null ? [] : [['cursor', cursor]],
      },
      (body) => {
        const page = parseTicketListResponse(body);
        const items = cursor === null ? page.items : [...this.state.items, ...page.items];
        assertCommunicationOrder(
          items,
          (ticket) => ticket.ticketId,
          (a, b) =>
            descendingText(a.receivedAt, b.receivedAt) || descendingText(a.ticketId, b.ticketId),
        );
        return { items, cursor: page.nextCursor };
      },
    );
  }
  private loadDetail(id: string) {
    return this.load('detail:' + id, { kind: 'ticket', id }, (body) => {
      const detail = parseTicketDetailResponse(body);
      if (detail.ticketId !== id) throw new Error('Unexpected support detail');
      return { detail };
    });
  }
  submit(): Promise<void> {
    if (this.mutation !== null) return this.mutation;
    if (
      !this.presented ||
      !this.state.open ||
      !this.port.checkOwner(this.owner) ||
      this.state.expired
    )
      return Promise.resolve();
    if (this.port.now() < this.state.retryAt) {
      this.publish({
        error: '접수 횟수 제한으로 기다리는 중이에요. 잠시 후 직접 다시 시도해 주세요.',
      });
      return Promise.resolve();
    }
    if (
      this.pending !== null &&
      this.port.now() >=
        parseSupportIdempotencyKey(this.pending.key).issuedAtMilliseconds + 86_400_000
    ) {
      this.publish({
        uncertain: true,
        expired: true,
        error: '접수 확인 기한이 지났어요. 내 문의에서 접수 여부를 확인한 뒤 새로 작성해 주세요.',
      });
      return Promise.resolve();
    }
    let body: string;
    try {
      const validated = parseTicketCreate({
        schemaVersion: 1,
        ...this.state.draft,
        diagnostics: null,
      });
      body =
        this.pending?.body ??
        canonicalSupportMutationPayload('CREATE_TICKET', {
          ...validated,
          diagnostics: this.state.draft.diagnostics ? this.port.diagnostics() : null,
        });
    } catch (failure) {
      const field =
        typeof failure === 'object' && failure !== null && 'field' in failure
          ? failure.field
          : null;
      this.publish({
        error: '제목은 1~80자, 내용은 1~5,000자로 입력해 주세요.',
        field: field === 'title' ? 'title' : 'body',
      });
      return Promise.resolve();
    }
    const wasUncertain = this.state.uncertain;
    const controller = new AbortController();
    this.mutationAbort = controller;
    this.publish({ busy: true, error: null, field: null });
    const operation = (async () => {
      try {
        if (this.pending === null) {
          const key = await this.port.createKey(this.owner);
          if (!this.owns() || controller.signal.aborted) return;
          this.pending = Object.freeze({ body, key });
        }
        const pending = this.pending;
        const result = await this.port.request(
          { kind: 'create-ticket', ...pending },
          controller.signal,
          this.owner,
        );
        if (!this.owns() || controller.signal.aborted || this.pending !== pending) return;
        this.complete(result, wasUncertain);
      } catch {
        if (this.owns() && !controller.signal.aborted)
          this.publish({ error: unknownCopy, uncertain: this.pending !== null });
      } finally {
        this.mutation = null;
        this.mutationAbort = null;
        this.publish({ busy: false });
      }
    })();
    this.mutation = operation;
    return operation;
  }
  private complete(result: WebCommunicationResult, wasUncertain: boolean) {
    if (result.kind === 'response' && result.status === 201) {
      const receipt = parseTicketReceiptResponse(result.body);
      this.pending = null;
      this.publish({
        receipt,
        view: 'receipt',
        draft: blank(),
        error: null,
        field: null,
        uncertain: false,
        expired: false,
        retryAt: 0,
      });
      return;
    }
    if (result.kind === 'response') {
      const problem = parseCommunicationProblem(result.body, result.status);
      if (problem.code === 'IDEMPOTENCY_EXPIRED') {
        this.publish({
          uncertain: true,
          expired: true,
          error: '접수 확인 기한이 지났어요. 내 문의에서 접수 여부를 확인해 주세요.',
        });
        return;
      }
      if (problem.code === 'RATE_LIMITED') {
        if (!wasUncertain) this.pending = null;
        this.publish({
          uncertain: wasUncertain,
          retryAt: Math.min(
            Number.MAX_SAFE_INTEGER,
            this.port.now() + (result.retryAfterSeconds ?? 60) * 1_000,
          ),
          error: '접수 횟수 제한에 도달했어요. 입력은 유지되며 잠시 후 직접 다시 보낼 수 있어요.',
        });
        return;
      }
      if (
        !wasUncertain &&
        [
          'INVALID_REQUEST',
          'PAYLOAD_TOO_LARGE',
          'UNSUPPORTED_MEDIA_TYPE',
          'INVALID_IDEMPOTENCY_KEY',
          'FEATURE_UNAVAILABLE',
          'WRITE_DISABLED',
        ].includes(problem.code)
      ) {
        this.pending = null;
        this.publish({
          uncertain: false,
          error:
            problem.code === 'FEATURE_UNAVAILABLE' || problem.code === 'WRITE_DISABLED'
              ? '지금은 새 문의를 접수할 수 없어요. 입력 내용은 유지돼요.'
              : '입력 내용을 확인하고 다시 보내 주세요.',
          field: problem.field === 'title' || problem.field === 'body' ? problem.field : null,
        });
        return;
      }
    }
    if (result.kind === 'transport' && !result.outcomeUnknown && !wasUncertain) {
      this.pending = null;
      this.publish({
        uncertain: false,
        error: '전송을 시작하지 못했어요. 연결과 로그인 상태를 확인해 주세요.',
      });
      return;
    }
    this.publish({ uncertain: true, error: unknownCopy });
  }
  dispose() {
    this.disposed = true;
    this.cancelRead();
    this.mutationAbort?.abort();
    this.pending = null;
    this.state = initial();
    for (const listener of this.listeners) listener();
    this.listeners.clear();
  }
}
