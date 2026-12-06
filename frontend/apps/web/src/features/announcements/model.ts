import {
  parseAnnouncementDetailResponse,
  parseAnnouncementListResponse,
  type AnnouncementDetail,
  type AnnouncementSummary,
} from '@pinpop/shared/announcements';
import {
  assertCommunicationOrder,
  descendingText,
  parseCommunicationProblem,
} from '@pinpop/shared/support';
import { requestPublicCommunication, type PublicCommunicationRequest } from '../auth';
import { CommunicationReadFlight } from '../support';

export type AnnouncementState = Readonly<{
  items: readonly AnnouncementSummary[];
  cursor: string | null;
  selected: string | null;
  detail: AnnouncementDetail | null;
  loading: boolean;
  error: string | null;
}>;
export class AnnouncementController {
  private state: AnnouncementState = {
    items: [],
    cursor: null,
    selected: null,
    detail: null,
    loading: true,
    error: null,
  };
  private readonly listeners = new Set<() => void>();
  private readonly reads = new CommunicationReadFlight();
  private visible = false;
  private generation = 0;
  constructor(private readonly request = requestPublicCommunication) {}
  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  private publish(patch: Partial<AnnouncementState>) {
    this.state = { ...this.state, ...patch };
    for (const listener of this.listeners) listener();
  }
  setVisible(visible: boolean) {
    if (this.visible === visible) return;
    this.visible = visible;
    if (!visible) {
      this.generation++;
      this.reads.cancel();
      this.publish({ loading: false });
    } else void this.refresh();
  }
  select(id: string) {
    this.generation++;
    this.reads.cancel();
    this.publish({ selected: id, detail: null, error: null });
    void this.refresh();
  }
  list() {
    this.generation++;
    this.reads.cancel();
    this.publish({ selected: null, detail: null, error: null });
    void this.refresh();
  }
  refresh(): Promise<void> {
    return this.state.selected === null
      ? this.loadList(null)
      : this.load(
          'detail:' + this.state.selected,
          { kind: 'announcement', id: this.state.selected },
          (body) => {
            const detail = parseAnnouncementDetailResponse(body);
            if (detail.id !== this.state.selected)
              throw new Error('Unexpected announcement detail');
            return { detail };
          },
        );
  }
  next() {
    if (this.state.selected === null && this.state.cursor && !this.state.loading)
      void this.loadList(this.state.cursor);
  }
  private loadList(cursor: string | null) {
    return this.load(
      'list:' + (cursor ?? ''),
      { kind: 'announcements', query: cursor === null ? [] : [['cursor', cursor]] },
      (body) => {
        const page = parseAnnouncementListResponse(body);
        const items = cursor === null ? page.items : [...this.state.items, ...page.items];
        assertCommunicationOrder(
          items,
          (item) => item.id,
          (a, b) =>
            Number(b.pinned) - Number(a.pinned) ||
            descendingText(a.publishedAt, b.publishedAt) ||
            descendingText(a.id, b.id),
        );
        return { items, cursor: page.nextCursor };
      },
    );
  }
  private load(
    key: string,
    request: PublicCommunicationRequest,
    apply: (body: unknown) => Partial<AnnouncementState>,
  ) {
    const generation = this.generation;
    const visible = () => this.visible && generation === this.generation;
    return this.reads.run(key, visible, async (signal) => {
      if (!visible()) return;
      this.publish({ loading: true, error: null });
      try {
        const result = await this.request(request, signal);
        if (signal.aborted || !visible()) return;
        if (result.kind === 'response' && result.status === 200) this.publish(apply(result.body));
        else if (result.kind === 'response') {
          const problem = parseCommunicationProblem(result.body, result.status);
          this.publish({
            error:
              problem.code === 'NOT_FOUND'
                ? '공지가 없거나 게시가 취소됐어요.'
                : problem.code === 'FEATURE_UNAVAILABLE'
                  ? '지금은 공지사항을 이용할 수 없어요.'
                  : '소식을 불러오지 못했어요. 다시 시도해 주세요.',
          });
        } else this.publish({ error: '소식을 불러오지 못했어요. 다시 시도해 주세요.' });
      } catch {
        if (!signal.aborted && visible())
          this.publish({ error: '소식을 불러오지 못했어요. 다시 시도해 주세요.' });
      } finally {
        if (!signal.aborted && visible()) this.publish({ loading: false });
      }
    });
  }
}
