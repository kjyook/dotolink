import {
  assertCommunicationOrder,
  descendingText,
  canonicalSupportMutationPayload,
  parseCommunicationProblem,
  parseOperatorCapabilities,
  parseOperatorTicketDetailResponse,
  parseOperatorTicketListResponse,
  parseSupportIdempotencyKey,
  type OperatorCapability,
  type OperatorTicketDetail,
  type OperatorTicketSummary,
} from '@pinpop/shared/support';
import {
  parseAnnouncementMutationReceiptResponse,
  parseOperatorAnnouncementListResponse,
  type AnnouncementWrite,
  type OperatorAnnouncement,
} from '@pinpop/shared/announcements';
import type {
  CommunicationOwner,
  PrivateCommunicationRequest,
  WebCommunicationPort,
} from '../auth';
import { CommunicationReadFlight } from '../support';
import { CommunityReviewController } from './community-review-model';
import { PhotoRepairController } from './photo-repair-model';
import { RetentionOperationsController } from './retention-model';

export type OperatorAction =
  'reply' | 'acknowledge' | 'retry-notification' | 'create-announcement' | 'update-announcement';
type Plan = Readonly<{ kind: OperatorAction; id: string | null; body: string; label: string }>;
export type OperatorFilters = Readonly<{
  category: string;
  reviewState: string;
  replyState: string;
  ticketNumber: string;
  status: string;
}>;
export type OperatorState = Readonly<{
  capabilities: readonly OperatorCapability[];
  admitted: boolean;
  loading: boolean;
  busy: boolean;
  tab: 'tickets' | 'announcements';
  editor: 'ticket' | 'announcement' | null;
  tickets: readonly OperatorTicketSummary[];
  notices: readonly OperatorAnnouncement[];
  cursor: string | null;
  waitMinutes: number;
  ticket: OperatorTicketDetail | null;
  announcement: OperatorAnnouncement | null;
  draft: AnnouncementWrite;
  replyDraft: string;
  conflict: boolean;
  filters: OperatorFilters;
  error: string | null;
  message: string | null;
  field: 'title' | 'body' | null;
  confirm: string | null;
  discard: boolean;
  uncertain: boolean;
  expired: boolean;
  pendingLabel: string | null;
  retryAt: number;
}>;
const blankNotice = (): AnnouncementWrite => ({
  schemaVersion: 1,
  category: 'GENERAL',
  title: '',
  body: '',
  pinned: false,
  status: 'DRAFT',
});
const initial = (): OperatorState => ({
  capabilities: [],
  admitted: false,
  loading: true,
  busy: false,
  tab: 'tickets',
  editor: null,
  tickets: [],
  notices: [],
  cursor: null,
  waitMinutes: 0,
  ticket: null,
  announcement: null,
  draft: blankNotice(),
  replyDraft: '',
  conflict: false,
  filters: { category: '', reviewState: '', replyState: '', ticketNumber: '', status: '' },
  error: null,
  message: null,
  field: null,
  confirm: null,
  discard: false,
  uncertain: false,
  expired: false,
  pendingLabel: null,
  retryAt: 0,
});
export class WebOperatorController {
  private state = initial();
  private readonly listeners = new Set<() => void>();
  private readonly reads = new CommunicationReadFlight();
  private generation = 0;
  private permissionGeneration = 0;
  private reloadRequested = false;
  private discardKeepsDraft = false;
  private readonly noticePages = new Map<string, readonly (readonly [string, string])[]>();
  private selectedNoticePage: readonly (readonly [string, string])[] = [];
  private visible = false;
  private disposed = false;
  private selectedTicket: string | null = null;
  private plan: Plan | null = null;
  private pending: Readonly<{
    plan: Plan;
    request: PrivateCommunicationRequest;
    key: string;
  }> | null = null;
  private mutation: Promise<void> | null = null;
  private mutationAbort: AbortController | null = null;
  readonly photos: PhotoRepairController;
  readonly community: CommunityReviewController;
  readonly retention: RetentionOperationsController;
  private discardAction: (() => void) | null = null;
  constructor(
    private readonly port: WebCommunicationPort,
    readonly owner: CommunicationOwner,
    private readonly now = () => Date.now(),
  ) {
    this.photos = new PhotoRepairController(port, owner);
    this.community = new CommunityReviewController(port, owner);
    this.retention = new RetentionOperationsController(port, owner, () => {
      this.permissionGeneration++;
      this.cancelRead();
      this.publish({
        loading: false,
        capabilities: this.state.capabilities.filter(capability => capability !== 'announcement.manage'),
        error: '푸시 알림 발송 권한이 없어요.',
      });
    });
  }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  owns = () => !this.disposed && this.port.currentOwner() === this.owner;
  has = (capability: OperatorCapability) => this.state.capabilities.includes(capability);
  locked = () => this.pending !== null || this.state.busy;
  dirty = () =>
    this.state.replyDraft !== '' ||
    (this.state.editor === 'announcement' &&
      JSON.stringify(this.state.draft) !==
        JSON.stringify(
          this.state.announcement === null
            ? blankNotice()
            : this.noticeDraft(this.state.announcement),
        ));
  private noticeDraft(notice: OperatorAnnouncement): AnnouncementWrite {
    return {
      schemaVersion: 1,
      category: notice.category,
      title: notice.title,
      body: notice.body,
      pinned: notice.pinned,
      status: notice.status,
    };
  }
  private publish(patch: Partial<OperatorState>) {
    if (!this.owns()) return;
    this.state = { ...this.state, ...patch };
    this.retention.setAuthority(this.has('announcement.manage'), this.visible);
    for (const listener of this.listeners) listener();
  }
  private cancelRead() {
    this.generation++;
    this.reads.cancel();
  }
  private forbidden() {
    this.permissionGeneration++;
    this.reloadRequested = false;
    this.noticePages.clear();
    this.selectedNoticePage = [];
    this.pending = null;
    this.plan = null;
    this.selectedTicket = null;
    this.cancelRead();
    this.publish({
      ...initial(),
      admitted: true,
      loading: false,
      error: '운영 권한이 없어요. 권한이 있는 운영 계정으로 확인해 주세요.',
    });
  }
  setVisible(visible: boolean) {
    if (visible === this.visible) return;
    this.visible = visible;
    this.retention.setAuthority(this.has('announcement.manage'), visible);
    if (!visible) {
      this.photos.setVisible(false);
      this.cancelRead();
      this.publish({ loading: false });
    } else {
      if (!this.pending) void this.refresh();
      this.photos.setVisible(true);
    }
  }
  private navigate(action: () => void, keepDraftUntilRead = false) {
    if (this.locked()) return;
    if (this.dirty()) {
      this.discardAction = action;
      this.discardKeepsDraft = keepDraftUntilRead;
      this.publish({ discard: true, confirm: '작성한 내용을 지우고 이동할까요?' });
    } else action();
  }
  cancelConfirm() {
    this.plan = null;
    this.discardAction = null;
    this.discardKeepsDraft = false;
    this.publish({ confirm: null, discard: false });
  }
  confirmDiscard() {
    if (!this.state.discard || this.state.busy) return;
    const action = this.discardAction;
    this.discardAction = null;
    this.plan = null;
    this.publish(
      this.discardKeepsDraft
        ? { confirm: null, discard: false }
        : { replyDraft: '', draft: blankNotice(), confirm: null, discard: false },
    );
    this.discardKeepsDraft = false;
    action?.();
  }
  tab(tab: OperatorState['tab']) {
    this.navigate(() => {
      this.selectedTicket = null;
      this.cancelRead();
      this.publish({
        tab,
        editor: null,
        ticket: null,
        announcement: null,
        cursor: null,
        replyDraft: '',
        draft: blankNotice(),
        conflict: false,
        error: null,
      });
      void this.refresh();
    });
  }
  filters(filters: OperatorFilters) {
    this.navigate(() => {
      this.cancelRead();
      this.publish({
        filters,
        editor: null,
        ticket: null,
        announcement: null,
        cursor: null,
        error: null,
      });
      void this.refresh();
    });
  }
  openTicket(id: string) {
    this.navigate(() => {
      this.selectedTicket = id;
      this.cancelRead();
      this.publish({ editor: 'ticket', ticket: null, replyDraft: '', error: null, message: null });
      void this.refresh();
    });
  }
  openAnnouncement(id: string | null) {
    this.navigate(() => {
      const notice = id === null ? null : this.state.notices.find((item) => item.id === id);
      if (id !== null && !notice) return;
      this.selectedNoticePage = id === null ? [] : (this.noticePages.get(id) ?? []);
      this.cancelRead();
      this.publish({
        editor: 'announcement',
        announcement: notice ?? null,
        draft: notice ? this.noticeDraft(notice) : blankNotice(),
        conflict: false,
        error: null,
        message: null,
      });
    });
  }
  closeEditor() {
    if (this.pending) {
      this.cancelRead();
      this.publish({ editor: null, loading: false });
      return;
    }
    this.navigate(() => {
      this.selectedTicket = null;
      this.cancelRead();
      this.publish({
        editor: null,
        ticket: null,
        announcement: null,
        replyDraft: '',
        draft: blankNotice(),
        conflict: false,
      });
      void this.refresh();
    });
  }
  editReply(replyDraft: string) {
    if (!this.locked() && this.state.confirm === null && this.has('support.manage'))
      this.publish({ replyDraft, field: null, error: null });
  }
  editNotice(patch: Partial<AnnouncementWrite>) {
    if (!this.locked() && this.state.confirm === null && this.has('announcement.manage'))
      this.publish({
        draft: { ...this.state.draft, ...patch, schemaVersion: 1 },
        field: null,
        error: null,
      });
  }
  reloadAnnouncement() {
    this.navigate(() => {
      this.reloadRequested = true;
      this.publish({ conflict: true, error: null });
      void this.refresh();
    }, true);
  }
  refresh(): Promise<void> {
    return this.load(null);
  }
  next() {
    if (this.state.cursor && !this.state.loading && !this.state.editor)
      void this.load(this.state.cursor);
  }
  private async value(
    request: PrivateCommunicationRequest,
    signal: AbortSignal,
    current: () => boolean,
  ) {
    const result = await this.port.request(request, signal, this.owner);
    if (signal.aborted || !current()) throw new Error('Stale operator response');
    if (result.kind === 'response' && result.status === 200) return result.body;
    if (
      result.kind === 'response' &&
      parseCommunicationProblem(result.body, result.status).code === 'OPERATOR_FORBIDDEN'
    )
      this.forbidden();
    throw new Error('Operator response unavailable');
  }
  private load(cursor: string | null) {
    if (this.pending && !this.state.expired) return Promise.resolve();
    const generation = this.generation;
    const current = () => this.visible && this.owns() && generation === this.generation;
    const key = [
      this.state.tab,
      this.state.editor,
      this.selectedTicket,
      JSON.stringify(this.state.filters),
      cursor,
    ].join(':');
    return this.reads.run(key, current, async (signal) => {
      this.publish({ loading: true, error: null });
      try {
        const capabilities = parseOperatorCapabilities(
          await this.value({ kind: 'capabilities' }, signal, current),
        ).capabilities;
        if (signal.aborted || !current()) return;
        if (
          capabilities.length === 0 ||
          this.state.capabilities.some((capability) => !capabilities.includes(capability))
        ) {
          this.forbidden();
          if (capabilities.length === 0) return;
          this.publish({
            capabilities,
            error: '운영 권한이 변경됐어요. 화면을 다시 선택해 주세요.',
          });
          return;
        }
        let tab = this.state.tab;
        if (
          tab === 'tickets' &&
          !capabilities.includes('support.read') &&
          !capabilities.includes('support.manage')
        )
          tab = 'announcements';
        if (tab === 'announcements' && !capabilities.includes('announcement.manage'))
          tab = 'tickets';
        this.publish({ capabilities, admitted: true, tab });
        if (this.state.editor === 'announcement') {
          // Editor verification never replaces a different filtered/paginated list.
          const page = parseOperatorAnnouncementListResponse(
            await this.value(
              {
                kind: 'operator-announcements',
                query: this.selectedNoticePage,
              },
              signal,
              current,
            ),
          );
          if (!current() || signal.aborted) return;
          let selected = page.items.find((notice) => notice.id === this.state.announcement?.id);
          if (!selected && this.state.announcement !== null && this.selectedNoticePage.length > 0) {
            const first = parseOperatorAnnouncementListResponse(
              await this.value(
                {
                  kind: 'operator-announcements',
                  query: [],
                },
                signal,
                current,
              ),
            );
            if (!current() || signal.aborted) return;
            selected = first.items.find((notice) => notice.id === this.state.announcement?.id);
            if (selected) this.selectedNoticePage = [];
          }
          const changed =
            this.state.announcement !== null &&
            (selected === undefined || selected.revision !== this.state.announcement.revision);
          if (this.reloadRequested) {
            this.reloadRequested = false;
            if (selected)
              this.publish({
                announcement: selected,
                draft: this.noticeDraft(selected),
                conflict: false,
              });
            else
              this.publish({
                conflict: true,
                error:
                  '이 페이지에서 최신본을 확인하지 못했어요. 입력은 유지했으니 닫고 목록을 새로고침해 다시 선택해 주세요.',
              });
          } else if (changed && this.dirty()) this.publish({ conflict: true });
          else if (changed && selected)
            this.publish({ announcement: selected, draft: this.noticeDraft(selected) });
        } else if (this.state.editor === 'ticket' && this.selectedTicket !== null) {
          const ticket = parseOperatorTicketDetailResponse(
            await this.value(
              {
                kind: 'operator-ticket',
                id: this.selectedTicket,
              },
              signal,
              current,
            ),
          );
          if (!current() || signal.aborted) return;
          if (ticket.ticketId !== this.selectedTicket) throw new Error('Operator target mismatch');
          this.publish({
            ticket,
            waitMinutes: Math.max(
              0,
              Math.floor((this.now() - Date.parse(ticket.receivedAt)) / 60_000),
            ),
          });
        } else if (tab === 'tickets') {
          const query: [string, string][] = [];
          for (const field of ['category', 'reviewState', 'replyState', 'ticketNumber'] as const)
            if (this.state.filters[field]) query.push([field, this.state.filters[field]]);
          if (cursor !== null) query.push(['cursor', cursor]);
          const page = parseOperatorTicketListResponse(
            await this.value({ kind: 'operator-tickets', query }, signal, current),
          );
          if (!current() || signal.aborted) return;
          const tickets = cursor === null ? page.items : [...this.state.tickets, ...page.items];
          assertCommunicationOrder(
            tickets,
            (item) => item.ticketId,
            (a, b) =>
              descendingText(a.receivedAt, b.receivedAt) || descendingText(a.ticketId, b.ticketId),
          );
          this.publish({ tickets, cursor: page.nextCursor });
        } else {
          const query: [string, string][] = this.state.filters.status
            ? [['status', this.state.filters.status]]
            : [];
          if (cursor !== null) query.push(['cursor', cursor]);
          const page = parseOperatorAnnouncementListResponse(
            await this.value({ kind: 'operator-announcements', query }, signal, current),
          );
          if (!current() || signal.aborted) return;
          if (cursor === null) this.noticePages.clear();
          for (const notice of page.items)
            this.noticePages.set(
              notice.id,
              query.map(([key, value]) => [key, value] as const),
            );
          const notices = cursor === null ? page.items : [...this.state.notices, ...page.items];
          assertCommunicationOrder(
            notices,
            (item) => item.id,
            (a, b) => descendingText(a.updatedAt, b.updatedAt) || descendingText(a.id, b.id),
          );
          this.publish({ notices, cursor: page.nextCursor });
        }
      } catch {
        if (current() && !signal.aborted)
          this.publish({ error: '운영 자료를 불러오지 못했어요. 다시 시도해 주세요.' });
      } finally {
        if (current() && !signal.aborted) this.publish({ loading: false });
      }
    });
  }
  ask(kind: OperatorAction, status = this.state.draft.status) {
    if (this.locked() || this.state.loading || !this.visible || !this.port.checkOwner(this.owner))
      return;
    try {
      const notice = kind === 'create-announcement' || kind === 'update-announcement';
      if (!this.has(notice ? 'announcement.manage' : 'support.manage')) return;
      let id: string | null = null,
        body: string,
        label: string;
      if (notice) {
        if (this.state.conflict) return;
        id = this.state.announcement?.id ?? null;
        if ((kind === 'create-announcement') !== (id === null)) return;
        body = canonicalSupportMutationPayload(
          kind === 'create-announcement' ? 'CREATE_ANNOUNCEMENT' : 'UPDATE_ANNOUNCEMENT',
          {
            ...this.state.draft,
            status: kind === 'create-announcement' ? 'DRAFT' : status,
            ...(id === null ? {} : { expectedRevision: this.state.announcement!.revision }),
          },
        );
        label =
          status === 'PUBLISHED' && this.state.announcement?.status !== 'PUBLISHED'
            ? '공지 발행'
            : status === 'WITHDRAWN'
              ? '공지 게시 취소'
              : '공지 저장';
      } else {
        id = this.state.ticket?.ticketId ?? null;
        if (id === null) return;
        if (kind === 'reply' && this.state.ticket?.reply !== null) return;
        if (kind === 'acknowledge' && this.state.ticket?.review.state !== 'UNREVIEWED') return;
        if (
          kind === 'retry-notification' &&
          (this.state.ticket?.delivery.state !== 'FAILED' ||
            this.state.ticket.delivery.manualAttempts >= 3 ||
            this.state.ticket.delivery.attempts >= 9)
        )
          return;
        body = canonicalSupportMutationPayload(
          kind === 'reply'
            ? 'PUBLISH_REPLY'
            : kind === 'acknowledge'
              ? 'ACKNOWLEDGE_TICKET'
              : 'RETRY_NOTIFICATION',
          kind === 'reply'
            ? { schemaVersion: 1, body: this.state.replyDraft }
            : { schemaVersion: 1 },
        );
        label =
          kind === 'reply'
            ? '답변 게시'
            : kind === 'acknowledge'
              ? '운영 확인 처리'
              : '알림 재전송 요청';
      }
      this.plan = Object.freeze({ kind, id, body, label });
      this.publish({ confirm: label + '를 진행할까요?', discard: false, error: null, field: null });
    } catch (failure) {
      const field =
        typeof failure === 'object' && failure !== null && 'field' in failure
          ? failure.field
          : null;
      this.publish({
        error: '입력 길이와 내용을 확인해 주세요.',
        field: field === 'title' ? 'title' : 'body',
      });
    }
  }
  confirmMutation(): Promise<void> {
    if (!this.plan || this.state.discard) return Promise.resolve();
    return this.perform(this.plan);
  }
  retryMutation(): Promise<void> {
    return this.pending === null ? Promise.resolve() : this.perform(this.pending.plan);
  }
  clearExpired() {
    if (!this.state.expired || this.state.busy) return;
    this.discardAction = () => {
      this.pending = null;
      this.plan = null;
      this.publish({
        uncertain: false,
        expired: false,
        pendingLabel: null,
        replyDraft: '',
        draft: blankNotice(),
        editor: null,
        ticket: null,
        announcement: null,
        retryAt: 0,
      });
      void this.refresh();
    };
    this.publish({
      discard: true,
      confirm: '이미 반영됐을 수 있어요. 최신 자료를 확인한 뒤 입력을 비울까요?',
    });
  }
  private perform(plan: Plan): Promise<void> {
    if (this.mutation) return this.mutation;
    if (!this.visible || !this.port.checkOwner(this.owner) || this.state.expired)
      return Promise.resolve();
    if (this.now() < this.state.retryAt) {
      this.publish({
        confirm: null,
        error: '서버 대기 시간 동안에는 요청할 수 없어요. 잠시 후 직접 다시 시도해 주세요.',
      });
      return Promise.resolve();
    }
    if (
      this.pending &&
      this.now() >= parseSupportIdempotencyKey(this.pending.key).issuedAtMilliseconds + 86_400_000
    ) {
      this.publish({
        uncertain: true,
        expired: true,
        confirm: null,
        error: '같은 요청으로 확인할 수 있는 24시간이 지났어요. 최신 자료를 먼저 확인해 주세요.',
      });
      return Promise.resolve();
    }
    const wasUncertain = this.state.uncertain;
    const controller = new AbortController();
    this.mutationAbort = controller;
    this.publish({ busy: true, confirm: null, error: null, field: null, message: null });
    const permissionGeneration = this.permissionGeneration;
    const current = () =>
      this.owns() &&
      !controller.signal.aborted &&
      permissionGeneration === this.permissionGeneration;
    const operation = (async () => {
      try {
        const capabilities = parseOperatorCapabilities(
          await this.value({ kind: 'capabilities' }, controller.signal, current),
        ).capabilities;
        const required =
          plan.kind === 'create-announcement' || plan.kind === 'update-announcement'
            ? 'announcement.manage'
            : 'support.manage';
        if (!capabilities.includes(required)) {
          this.forbidden();
          return;
        }
        this.publish({ capabilities });
        if (this.pending === null) {
          const key = await this.port.createKey(this.owner);
          if (!current()) return;
          const request = (
            plan.id === null
              ? { kind: plan.kind, body: plan.body, key }
              : { kind: plan.kind, id: plan.id, body: plan.body, key }
          ) as PrivateCommunicationRequest;
          this.pending = Object.freeze({ plan, request, key });
        }
        const pending = this.pending;
        const result = await this.port.request(pending.request, controller.signal, this.owner);
        if (!current() || pending !== this.pending) return;
        const expected =
          plan.kind === 'reply' || plan.kind === 'create-announcement'
            ? 201
            : plan.kind === 'retry-notification'
              ? 202
              : 200;
        if (result.kind === 'response' && result.status === expected) {
          if (plan.kind === 'create-announcement' || plan.kind === 'update-announcement')
            parseAnnouncementMutationReceiptResponse(result.body);
          this.pending = null;
          this.plan = null;
          const notice = plan.kind === 'create-announcement' || plan.kind === 'update-announcement';
          this.publish({
            uncertain: false,
            expired: false,
            pendingLabel: null,
            replyDraft: '',
            message: plan.label + ' 요청이 완료됐어요. 최신 자료를 다시 확인합니다.',
            ...(notice ? { editor: null, announcement: null, draft: blankNotice() } : {}),
          });
          void this.refresh();
          return;
        }
        if (result.kind === 'response') {
          const problem = parseCommunicationProblem(result.body, result.status);
          if (problem.code === 'OPERATOR_FORBIDDEN') {
            this.forbidden();
            return;
          }
          if (problem.code === 'IDEMPOTENCY_EXPIRED') {
            this.publish({
              uncertain: true,
              expired: true,
              pendingLabel: plan.label,
              error:
                '같은 요청으로 확인할 수 있는 기한이 지났어요. 최신 자료를 먼저 확인해 주세요.',
            });
            return;
          }
          if (problem.code === 'RATE_LIMITED') {
            if (!wasUncertain) {
              this.pending = null;
              this.plan = null;
            }
            this.publish({
              uncertain: wasUncertain,
              pendingLabel: wasUncertain ? plan.label : null,
              retryAt: Math.min(
                Number.MAX_SAFE_INTEGER,
                this.now() + (result.retryAfterSeconds ?? 60) * 1_000,
              ),
              error:
                '서버가 요청 대기를 안내했어요. 입력은 유지되며 잠시 후 직접 다시 시도할 수 있어요.',
            });
            return;
          }
          if (
            !wasUncertain &&
            [
              'REVISION_CONFLICT',
              'REPLY_ALREADY_EXISTS',
              'NOTIFICATION_RETRY_NOT_ALLOWED',
              'INVALID_REQUEST',
              'INVALID_IDEMPOTENCY_KEY',
              'PAYLOAD_TOO_LARGE',
              'UNSUPPORTED_MEDIA_TYPE',
              'FEATURE_UNAVAILABLE',
              'WRITE_DISABLED',
              'NOT_FOUND',
            ].includes(problem.code)
          ) {
            this.pending = null;
            this.plan = null;
            this.publish({
              uncertain: false,
              pendingLabel: null,
              conflict: problem.code === 'REVISION_CONFLICT',
              error:
                problem.code === 'REVISION_CONFLICT'
                  ? '다른 운영자가 공지를 수정했어요. 입력을 보존했으니 최신본을 명시적으로 다시 불러와 주세요.'
                  : problem.code === 'REPLY_ALREADY_EXISTS'
                    ? '이미 답변이 게시됐어요. 입력은 보존했으며 최신 상세에서 답변을 확인해 주세요.'
                    : '요청을 반영하지 못했어요. 입력을 확인하거나 최신 자료를 다시 불러와 주세요.',
            });
            return;
          }
        }
        this.publish({
          uncertain: true,
          pendingLabel: plan.label,
          error: '처리 결과가 불명확해요. 같은 요청으로 결과를 확인하거나 창을 닫을 수 있어요.',
        });
      } catch {
        if (current())
          this.publish({
            uncertain: this.pending !== null || wasUncertain,
            pendingLabel: this.pending ? plan.label : null,
            error: this.pending
              ? '처리 결과를 확인하지 못했어요. 같은 요청으로 다시 확인해 주세요.'
              : '요청을 시작하지 못했어요. 입력은 유지돼요.',
          });
      } finally {
        this.mutation = null;
        this.mutationAbort = null;
        this.publish({ busy: false });
      }
    })();
    this.mutation = operation;
    return operation;
  }
  dispose() {
    this.photos.dispose();
    this.community.dispose();
    this.retention.dispose();
    this.disposed = true;
    this.cancelRead();
    this.mutationAbort?.abort();
    this.pending = null;
    this.plan = null;
    this.discardAction = null;
    this.reloadRequested = false;
    this.discardKeepsDraft = false;
    this.noticePages.clear();
    this.selectedNoticePage = [];
    this.state = initial();
    for (const listener of this.listeners) listener();
    this.listeners.clear();
  }
}
