import type { CommunityModerationAction, CommunityReportQueueItem, CommunityReportReason } from '@pinpop/shared/community-board';
import type { CommunicationOwner, WebCommunicationPort, WebCommunicationResult } from '../auth';

export const communityTargetLabels = { POST: '글', COMMENT: '댓글', USER: '이웃' } as const;
export const communityStateLabels = {
  HIDDEN: '자동 숨김', VISIBLE: '신고 접수', USER: '신고 접수', REMOVED: '삭제됨', DELETED: '작성자 삭제',
} as const;
export const communityReasonLabels: Readonly<Record<CommunityReportReason, string>> = {
  SPAM: '스팸·광고', ABUSE: '욕설·비하', SEXUAL: '음란·선정적인 내용', PRIVACY: '개인정보 노출', FALSE_INFO: '사실과 다른 정보', OTHER: '기타',
};
export const communityActionLabels: Readonly<Record<CommunityModerationAction, string>> = {
  RESTORE: '복구', REMOVE: '삭제', DISMISS: '숨김 없이 종결',
};
/** A user report is only closed (nothing to hide), so it reads "종결". */
export const communityActionLabel = (item: CommunityReportQueueItem, action: CommunityModerationAction) =>
  item.targetKind === 'USER' ? '종결' : communityActionLabels[action];

/** R14/R18 decisions offered per row: a hidden item restores or removes, a visible one dismisses or removes, a user only dismisses. */
export function communityActions(item: CommunityReportQueueItem): readonly CommunityModerationAction[] {
  if (item.targetKind === 'USER') return ['DISMISS'];
  if (item.state === 'HIDDEN') return ['RESTORE', 'REMOVE'];
  if (item.state === 'VISIBLE') return ['DISMISS', 'REMOVE'];
  return ['DISMISS'];
}

type Decision = Readonly<{ item: CommunityReportQueueItem; action: CommunityModerationAction }>;
export type CommunityReviewState = Readonly<{
  /** `forbidden`: no `support.manage` (F2). `closed`: the server community flag is off or the route is absent (F3). */
  access: 'unknown' | 'allowed' | 'forbidden' | 'closed';
  loading: boolean;
  items: readonly CommunityReportQueueItem[];
  cursor: string | null;
  nextCursor: string | null;
  /** REMOVE waits for an explicit confirmation. */
  confirm: Decision | null;
  /** A sent decision whose outcome is unknown keeps its Idempotency-Key for the retry. */
  pending: Decision | null;
  running: boolean;
  message: string | null;
  error: string | null;
}>;
const initial = (): CommunityReviewState => ({
  access: 'unknown', loading: false, items: [], cursor: null, nextCursor: null, confirm: null, pending: null, running: false, message: null, error: null,
});
export const communityTargetKey = (item: CommunityReportQueueItem) => item.targetKind + ':' + item.targetId;

/** The community report queue in the operator console; reads only while its panel is shown. */
export class CommunityReviewController {
  private state = initial();
  private readonly listeners = new Set<() => void>();
  private visible = false;
  private disposed = false;
  private request: AbortController | null = null;
  private key: string | null = null;

  constructor(private readonly port: WebCommunicationPort, private readonly owner: CommunicationOwner) {}

  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };
  locked = () => this.state.running || this.state.pending !== null;

  private owns() { return !this.disposed && this.port.checkOwner(this.owner); }
  private current(signal: AbortController) { return this.owns() && this.visible && this.request === signal && !signal.signal.aborted; }
  private publish(patch: Partial<CommunityReviewState>) {
    if (!this.owns()) return;
    this.state = { ...this.state, ...patch };
    this.listeners.forEach(listener => listener());
  }
  /** 403 and 404 close the panel into the F2/F3 card; true when handled. */
  private denied(result: WebCommunicationResult): boolean {
    if (result.kind !== 'response' || (result.status !== 403 && result.status !== 404)) return false;
    this.key = null;
    this.publish({ ...initial(), access: result.status === 403 ? 'forbidden' : 'closed' });
    return true;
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
    this.publish({ loading: false, running: false, confirm: null });
  }

  dispose() {
    this.setVisible(false);
    this.disposed = true;
    this.key = null;
    this.state = initial();
    this.listeners.clear();
  }

  refresh = () => this.load(null);
  more = () => (this.state.nextCursor === null ? undefined : this.load(this.state.nextCursor));

  private async load(cursor: string | null) {
    if (!this.visible || !this.owns() || this.request || this.locked()) return;
    const request = new AbortController();
    this.request = request;
    // A reload replaces the rows, so an open removal confirmation is dropped with them.
    this.publish({ loading: true, error: null, confirm: null });
    try {
      const result = await this.port.request({ kind: 'operator-community-reports', cursor }, request.signal, this.owner);
      if (!this.current(request) || this.denied(result)) return;
      if (result.kind !== 'response' || result.status !== 200) throw new Error('Community queue unavailable');
      const page = result.body as Readonly<{ items: readonly CommunityReportQueueItem[]; nextCursor: string | null }>;
      this.publish({ access: 'allowed', items: page.items, cursor, nextCursor: page.nextCursor });
    } catch {
      if (this.current(request)) this.publish({ error: '커뮤니티 신고 목록을 불러오지 못했어요.' });
    } finally {
      if (this.current(request)) {
        this.request = null;
        this.publish({ loading: false });
      }
    }
  }

  /** REMOVE asks first; RESTORE and DISMISS are sent at once. */
  choose(item: CommunityReportQueueItem, action: CommunityModerationAction) {
    if (this.state.access !== 'allowed' || this.locked() || this.state.loading || !communityActions(item).includes(action)) return;
    if (action === 'REMOVE') return this.publish({ confirm: { item, action }, message: null });
    this.key = null;
    this.publish({ pending: { item, action }, message: null, error: null });
    return this.resume();
  }
  cancel = () => this.publish({ confirm: null });
  confirm = () => {
    const decision = this.state.confirm;
    if (!decision || this.locked()) return;
    this.key = null;
    this.publish({ confirm: null, pending: decision, message: null, error: null });
    return this.resume();
  };

  /** Sends the pending decision; an unknown outcome is resent with the same Idempotency-Key. */
  resume = async () => {
    const decision = this.state.pending;
    if (!decision || !this.visible || !this.owns() || this.request) return;
    const request = new AbortController();
    this.request = request;
    this.publish({ running: true, error: null });
    try {
      const key = this.key ?? await this.port.createKey(this.owner);
      if (!this.current(request)) return;
      this.key = key;
      const body = JSON.stringify({ targetKind: decision.item.targetKind, targetId: decision.item.targetId, action: decision.action });
      const result = await this.port.request({ kind: 'operator-community-moderate', body, key }, request.signal, this.owner);
      if (!this.current(request)) return;
      if (result.kind === 'response' && result.status === 404) {
        // A decision's 404 is also "already decided or gone" (another operator); the reload shows the switched-off card if the flag is off.
        this.key = null;
        this.request = null;
        this.publish({ pending: null, running: false, items: this.state.items.filter(item => communityTargetKey(item) !== communityTargetKey(decision.item)),
          message: '이미 처리됐거나 사라진 신고예요. 목록을 새로 불러왔어요.' });
        void this.load(null);
        return;
      }
      if (this.denied(result)) return;
      if (result.kind === 'response' && result.status === 204) {
        this.key = null;
        this.publish({
          pending: null, items: this.state.items.filter(item => communityTargetKey(item) !== communityTargetKey(decision.item)),
          message: `${communityTargetLabels[decision.item.targetKind]} 신고를 ${communityActionLabel(decision.item, decision.action)} 처리했어요.`,
        });
        return;
      }
      if (result.kind === 'response' && (result.status === 400 || result.status === 409)) {
        this.key = null;
        this.publish({ pending: null, error: '이 신고는 지금 처리할 수 없어요. 목록을 새로 불러와 확인해 주세요.' });
        return;
      }
      throw new Error('Community decision outcome unknown');
    } catch {
      if (this.current(request)) this.publish({ error: '처리 결과를 확인하지 못했어요. 같은 요청으로 이어서 확인해 주세요.' });
    } finally {
      if (this.current(request)) {
        this.request = null;
        this.publish({ running: false });
      }
    }
  };
}
